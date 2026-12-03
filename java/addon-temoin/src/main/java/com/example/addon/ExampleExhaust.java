package com.example.addon;

import dev.axion.api.content.ContentRegistrar;

/**
 * This mod's own procedural channel: exhaust smoke. A definition at schema 10 names it on a procedural track (the
 * diesel buggy does, on its hitch node, with the engine speed as source); on every drawn image, AXION hands the track's
 * value and the node's place to this mod's sink, on the client. The addon guide quotes it.
 */
public final class ExampleExhaust {

    // --8<-- [start:id]
    /** The channel, in this mod's namespace: a definition names it so. */
    public static final String EXHAUST = ExampleAddon.MOD_ID + ":exhaust";
    // --8<-- [end:id]

    private ExampleExhaust() {}

    // --8<-- [start:register]
    /**
     * Registers the channel, during this mod's registration phase. The sink is registered on both sides, but AXION only
     * calls it on a client: the client class it uses is loaded there, at the first call, and never on a dedicated server.
     */
    static void register(ContentRegistrar registrar) {
        registrar.registerChannel("exhaust", output -> ExampleExhaustSmoke.puff(output));
    }
    // --8<-- [end:register]
}
