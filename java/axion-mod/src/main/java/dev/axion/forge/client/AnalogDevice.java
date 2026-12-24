package dev.axion.forge.client;

import dev.axion.config.AxionConfig;
import dev.axion.definition.Seating;
import dev.axion.seat.DeviceMapping;
import dev.axion.seat.VehicleInput;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWGamepadState;

/**
 * Le périphérique analogique du joueur assis à un siège. Ni Minecraft 1.20.1 ni Forge 47 ne lisent de manette : le client
 * la lit lui-même par GLFW, la bibliothèque de fenêtre que le jeu charge déjà, et l'entrée du siège porte ses valeurs
 * telles quelles — ses nombres sont continus depuis toujours, seules les touches n'en tiraient que tout ou rien.
 *
 * <p>Il ne se lit que fenêtre au premier plan et sans écran ouvert, comme les touches. Thread du client seul.
 */
public final class AnalogDevice {

    /** D'où vient l'état du périphérique : GLFW, ou un essai et un film, qui n'ont pas de manette branchée. */
    public interface Reader {
        /**
         * {@return l'état du périphérique, {@code null} sans}
         *
         * @param chosen le rang du périphérique que la configuration veut, −1 pour le premier branché
         */
        DeviceMapping.Device read(int chosen);
    }

    private static Reader reader = AnalogDevice::glfw;
    private static AxionConfig read;
    private static DeviceMapping mapping;

    private AnalogDevice() {}

    /**
     * Remplace la lecture du périphérique, pour un essai ou un film.
     *
     * @param next la lecture ; {@code null} rend celle de GLFW
     */
    public static void readFrom(Reader next) {
        reader = next == null ? AnalogDevice::glfw : next;
    }

    /**
     * {@return l'entrée du clavier, complétée par le périphérique du joueur s'il en a un}
     *
     * @param keys l'entrée du clavier
     * @param seat le siège d'où elle part, {@code null} si sa definition manque
     */
    static VehicleInput complete(VehicleInput keys, Seating.Seat seat) {
        if (seat == null) {
            return keys;
        }
        AxionConfig config = DashboardOverlay.client();
        DeviceMapping.Device device = config.getBoolean("input.device") && listening()
                ? reader.read((int) config.getInt("input.device_rank")) : null;
        if (device == null) {
            // Même sans périphérique : la touche d'un contrôle qu'un axe mène n'est pas une demande à cet axe.
            return keys.withDevice(seat, control -> 0.0);
        }
        if (config != read) {
            mapping = DeviceMapping.of(config::getString, path -> path.startsWith("input.device_button_")
                    ? config.getInt(path) : config.getFloat(path));
            read = config;
        }
        return keys.withDevice(seat, control -> mapping.value(control, device))
                .withCommands(mapping.commands(device));
    }

    private static boolean listening() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.screen == null && minecraft.isWindowActive();
    }

    private static DeviceMapping.Device glfw(int chosen) {
        if (chosen >= 0) {
            return GLFW.glfwJoystickPresent(chosen) ? state(chosen) : null;
        }
        for (int rank = 0; rank <= GLFW.GLFW_JOYSTICK_LAST; rank++) {
            if (GLFW.glfwJoystickPresent(rank)) {
                return state(rank);
            }
        }
        return null;
    }

    /** L'état d'un périphérique branché : ses axes par rang et, si GLFW le connaît comme manette, ses axes nommés. */
    private static DeviceMapping.Device state(int rank) {
        FloatBuffer axes = GLFW.glfwGetJoystickAxes(rank);
        float[] raw = new float[axes == null ? 0 : axes.remaining()];
        if (axes != null) {
            axes.get(raw);
        }
        float[] named = new float[GLFW.GLFW_GAMEPAD_AXIS_LAST + 1];
        boolean[] held = new boolean[GLFW.GLFW_GAMEPAD_BUTTON_LAST + 1];
        try (GLFWGamepadState state = GLFWGamepadState.malloc()) {
            if (GLFW.glfwGetGamepadState(rank, state)) {
                state.axes().get(named);
                ByteBuffer buttons = state.buttons();
                for (int button = 0; button < held.length; button++) {
                    held[button] = buttons.get(button) == GLFW.GLFW_PRESS;
                }
                // GLFW rend une gâchette relâchée à −1.
                named[GLFW.GLFW_GAMEPAD_AXIS_LEFT_TRIGGER] = (named[GLFW.GLFW_GAMEPAD_AXIS_LEFT_TRIGGER] + 1f) / 2f;
                named[GLFW.GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER] = (named[GLFW.GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER] + 1f) / 2f;
            }
        }
        return new DeviceMapping.Device() {
            @Override
            public double named(DeviceMapping.Stick axis) {
                return named[rankOf(axis)];
            }

            @Override
            public double raw(int wanted) {
                return wanted < raw.length ? raw[wanted] : Double.NaN;
            }

            @Override
            public boolean held(DeviceMapping.Button button) {
                return held[rankOf(button)];
            }
        };
    }

    private static int rankOf(DeviceMapping.Stick axis) {
        return switch (axis) {
            case LEFT_X -> GLFW.GLFW_GAMEPAD_AXIS_LEFT_X;
            case LEFT_Y -> GLFW.GLFW_GAMEPAD_AXIS_LEFT_Y;
            case RIGHT_X -> GLFW.GLFW_GAMEPAD_AXIS_RIGHT_X;
            case RIGHT_Y -> GLFW.GLFW_GAMEPAD_AXIS_RIGHT_Y;
            case LEFT_TRIGGER -> GLFW.GLFW_GAMEPAD_AXIS_LEFT_TRIGGER;
            case RIGHT_TRIGGER -> GLFW.GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER;
        };
    }

    private static int rankOf(DeviceMapping.Button button) {
        return switch (button) {
            case A -> GLFW.GLFW_GAMEPAD_BUTTON_A;
            case B -> GLFW.GLFW_GAMEPAD_BUTTON_B;
            case X -> GLFW.GLFW_GAMEPAD_BUTTON_X;
            case Y -> GLFW.GLFW_GAMEPAD_BUTTON_Y;
            case LEFT_BUMPER -> GLFW.GLFW_GAMEPAD_BUTTON_LEFT_BUMPER;
            case RIGHT_BUMPER -> GLFW.GLFW_GAMEPAD_BUTTON_RIGHT_BUMPER;
            case BACK -> GLFW.GLFW_GAMEPAD_BUTTON_BACK;
            case START -> GLFW.GLFW_GAMEPAD_BUTTON_START;
            case LEFT_THUMB -> GLFW.GLFW_GAMEPAD_BUTTON_LEFT_THUMB;
            case RIGHT_THUMB -> GLFW.GLFW_GAMEPAD_BUTTON_RIGHT_THUMB;
            case DPAD_UP -> GLFW.GLFW_GAMEPAD_BUTTON_DPAD_UP;
            case DPAD_RIGHT -> GLFW.GLFW_GAMEPAD_BUTTON_DPAD_RIGHT;
            case DPAD_DOWN -> GLFW.GLFW_GAMEPAD_BUTTON_DPAD_DOWN;
            case DPAD_LEFT -> GLFW.GLFW_GAMEPAD_BUTTON_DPAD_LEFT;
        };
    }
}
