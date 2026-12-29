package com.example.addon;

import dev.axion.api.content.ContentRegistrar;
import dev.axion.api.input.InputAction;
import dev.axion.api.input.InputFrame;
import dev.axion.api.input.InputProvider;
import java.util.Optional;
import net.minecraft.client.KeyMapping;
import net.minecraft.network.chat.Component;

/**
 * The input provider: what AXION asks, each client tick, to know what the player commands. It reads this mod's own keys
 * ({@link ExampleKeys}) and fills the frame AXION hands it. The addon guide quotes it (page "Input").
 *
 * <p>Client only: it holds {@code KeyMapping}s, so {@link ExampleAddon} registers it on a client and nowhere else.
 */
public final class ExampleInput implements InputProvider {

    /** The provider, registered once. */
    public static final ExampleInput PROVIDER = new ExampleInput();

    private ExampleInput() {}

    // --8<-- [start:read]
    /**
     * Fills the frame of this tick. AXION calls it once per client tick, on the game thread, seated or not: keep it to a
     * few microseconds, and write only what is not neutral — the frame arrives empty.
     *
     * @param frame the frame of this tick
     */
    @Override
    public void read(InputFrame frame) {
        // A held key is reported at every tick it is held.
        for (int rank = 0; rank < ExampleKeys.COMMANDS.size(); rank++) {
            if (ExampleKeys.COMMANDS.get(rank).isDown()) {
                frame.hold(rank + 1);
            }
        }
        frame.pitch(axis(ExampleKeys.PITCH_UP, ExampleKeys.PITCH_DOWN))
                .roll(axis(ExampleKeys.ROLL_RIGHT, ExampleKeys.ROLL_LEFT))
                .yaw(axis(ExampleKeys.YAW_RIGHT, ExampleKeys.YAW_LEFT))
                .freeLook(ExampleKeys.FREE_LOOK.isDown());
        // A press is reported once: consumeClick() counts the presses since the last call, and spends them.
        frame.press(InputAction.GEAR_UP, presses(ExampleKeys.GEAR_UP))
                .press(InputAction.GEAR_DOWN, presses(ExampleKeys.GEAR_DOWN))
                .press(InputAction.MOUSE_MODE, presses(ExampleKeys.MOUSE_MODE))
                .press(InputAction.MOUSE_CENTER, presses(ExampleKeys.MOUSE_CENTER));
    }
    // --8<-- [end:read]

    // --8<-- [start:names]
    /**
     * The name of the key of a command, for the help line a seat shows when the player sits down.
     *
     * @param command the command number, from 1 to 16
     * @return its key as the player has bound it, empty for a number this mod has no key for
     */
    @Override
    public Optional<Component> commandKey(int command) {
        if (command < 1 || command > ExampleKeys.COMMANDS.size()) {
            return Optional.empty();
        }
        return Optional.of(ExampleKeys.COMMANDS.get(command - 1).getTranslatedKeyMessage());
    }

    /**
     * The name of the key of an action.
     *
     * @param action the action
     * @return its key, empty for the actions this mod has no key for
     */
    @Override
    public Optional<Component> actionKey(InputAction action) {
        return switch (action) {
            case GEAR_UP -> Optional.of(ExampleKeys.GEAR_UP.getTranslatedKeyMessage());
            case GEAR_DOWN -> Optional.of(ExampleKeys.GEAR_DOWN.getTranslatedKeyMessage());
            case MOUSE_MODE -> Optional.of(ExampleKeys.MOUSE_MODE.getTranslatedKeyMessage());
            case MOUSE_CENTER -> Optional.of(ExampleKeys.MOUSE_CENTER.getTranslatedKeyMessage());
        };
    }

    /**
     * The name of the free look key.
     *
     * @return its key as the player has bound it
     */
    @Override
    public Optional<Component> freeLookKey() {
        return Optional.of(ExampleKeys.FREE_LOOK.getTranslatedKeyMessage());
    }
    // --8<-- [end:names]

    /** Two opposite keys make one axis: 1, -1, or 0 when both or neither are held. */
    private static float axis(KeyMapping plus, KeyMapping minus) {
        return (plus.isDown() ? 1f : 0f) - (minus.isDown() ? 1f : 0f);
    }

    /** The presses of a key since the last call. */
    static int presses(KeyMapping key) {
        int presses = 0;
        while (key.consumeClick()) {
            presses++;
        }
        return presses;
    }

    // --8<-- [start:register]
    /**
     * Registers the provider, during this mod's registration phase.
     *
     * @param registrar what AXION hands this mod
     */
    public static void register(ContentRegistrar registrar) {
        registrar.registerInputProvider("keyboard", PROVIDER);
        // A second provider adds the mouse's side buttons: AXION merges every provider of every mod.
        registrar.registerInputProvider("mouse_buttons", ExampleMouseButtons.PROVIDER);
    }
    // --8<-- [end:register]
}
