package com.example.addon;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.content.ContentRegistrar;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * A number plate: this mod's own data on an assembly, written by the server and read by every player who sees the
 * vehicle. The server writes it under this mod's namespace in {@code customData}; because the mod registers a synced
 * data listener, AXION sends those bytes to the clients that track the assembly, and saves them with it. The addon guide
 * quotes it.
 */
public final class ExamplePlates {

    private ExamplePlates() {}

    // --8<-- [start:register]
    /**
     * Makes this mod's data travel to the clients, during this mod's registration phase. The listener is registered on
     * both sides, but AXION only calls it on a client: the client class it uses is loaded there, at the first call, and
     * never on a dedicated server.
     */
    static void register(ContentRegistrar registrar) {
        registrar.registerSyncedData((assembly, data) -> ExamplePlateNotice.show(read(assembly)));
    }
    // --8<-- [end:register]

    // --8<-- [start:write]
    /**
     * Puts a plate on an assembly, on the server thread. The players who track it receive it at the end of the tick.
     *
     * @return false if the plate is too long to be sent ({@code net.max_synced_custom_bytes}): nothing changes then
     */
    public static boolean write(Assembly assembly, String plate) {
        return assembly.customData().put(ExampleAddon.MOD_ID, plate.getBytes(StandardCharsets.UTF_8));
    }
    // --8<-- [end:write]

    // --8<-- [start:read]
    /** The plate of an assembly: the same call on the server and on a client, which only reads. */
    public static Optional<String> read(Assembly assembly) {
        return assembly.customData().get(ExampleAddon.MOD_ID)
                .map(bytes -> new String(bytes, StandardCharsets.UTF_8));
    }
    // --8<-- [end:read]
}
