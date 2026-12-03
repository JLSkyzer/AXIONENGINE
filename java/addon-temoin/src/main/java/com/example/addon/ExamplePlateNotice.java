package com.example.addon;

import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

/** The client side of {@link ExamplePlates}: a client class, which only the synced data listener calls. */
final class ExamplePlateNotice {

    private ExamplePlateNotice() {}

    // --8<-- [start:notice]
    /** A line above the hotbar when a plate arrives or changes. */
    static void show(Optional<String> plate) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null && plate.isPresent()) {
            player.displayClientMessage(Component.literal(plate.get()), true);
        }
    }
    // --8<-- [end:notice]
}
