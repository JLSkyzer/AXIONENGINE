package com.example.addon;

import dev.axion.api.input.InputAction;
import dev.axion.api.input.InputFrame;
import dev.axion.api.input.InputProvider;
import java.util.Optional;
import net.minecraft.network.chat.Component;

/**
 * A second input provider: the side buttons of the mouse change gear. It adds to {@link ExampleInput} — AXION asks every
 * provider and merges their frames: held commands are ORed, presses are added, axes are added and clamped to [-1, 1]. A
 * mod can offer a second layout this way, a gamepad, or a network link, without touching the first.
 *
 * <p>Client only, like {@link ExampleKeys}.
 */
public final class ExampleMouseButtons implements InputProvider {

    /** The provider, registered once. */
    public static final ExampleMouseButtons PROVIDER = new ExampleMouseButtons();

    private ExampleMouseButtons() {}

    @Override
    public void read(InputFrame frame) {
        frame.press(InputAction.GEAR_UP, ExampleInput.presses(ExampleKeys.GEAR_UP_BUTTON))
                .press(InputAction.GEAR_DOWN, ExampleInput.presses(ExampleKeys.GEAR_DOWN_BUTTON));
    }

    /**
     * The name of the side button of a gear action, tried after the keyboard's: the first provider with a name wins.
     *
     * @param action the action
     * @return the button, empty for any other action
     */
    @Override
    public Optional<Component> actionKey(InputAction action) {
        return switch (action) {
            case GEAR_UP -> Optional.of(ExampleKeys.GEAR_UP_BUTTON.getTranslatedKeyMessage());
            case GEAR_DOWN -> Optional.of(ExampleKeys.GEAR_DOWN_BUTTON.getTranslatedKeyMessage());
            default -> Optional.empty();
        };
    }
}
