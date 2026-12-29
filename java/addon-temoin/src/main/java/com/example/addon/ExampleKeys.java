package com.example.addon;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

/**
 * The keys that drive a vehicle: this mod's own {@link KeyMapping}s, registered the way any Minecraft mod registers keys.
 * AXION ENGINE provides no key at all — it only asks {@link ExampleInput}, each client tick, what the keys of this mod
 * command. The addon guide quotes this file (page "Input").
 *
 * <p>Client only: a dedicated server has no {@code KeyMapping} class, so nothing here is loaded there. Every key can be
 * rebound in the game's Controls menu, under this mod's category.
 */
@Mod.EventBusSubscriber(modid = ExampleAddon.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ExampleKeys {

    /** The category of this mod's keys in the Controls menu, translated in {@code lang/}. */
    public static final String CATEGORY = "key.categories." + ExampleAddon.MOD_ID;

    // --8<-- [start:keys]
    /** Gear up, for a {@code manual} gearbox. */
    public static final KeyMapping GEAR_UP = key("gear_up", GLFW.GLFW_KEY_R);
    /** Gear down. */
    public static final KeyMapping GEAR_DOWN = key("gear_down", GLFW.GLFW_KEY_F);

    // The sixteen generic commands: a seat's bindings and axes name them by number, and a definition says what each does.
    public static final KeyMapping COMMAND_1 = key("command_1", GLFW.GLFW_KEY_G);
    public static final KeyMapping COMMAND_2 = key("command_2", GLFW.GLFW_KEY_H);
    public static final KeyMapping COMMAND_3 = key("command_3", GLFW.GLFW_KEY_J);
    public static final KeyMapping COMMAND_4 = key("command_4", GLFW.GLFW_KEY_K);
    public static final KeyMapping COMMAND_5 = key("command_5", GLFW.GLFW_KEY_Y);
    public static final KeyMapping COMMAND_6 = key("command_6", GLFW.GLFW_KEY_U);
    public static final KeyMapping COMMAND_7 = key("command_7", GLFW.GLFW_KEY_B);
    public static final KeyMapping COMMAND_8 = key("command_8", GLFW.GLFW_KEY_N);
    public static final KeyMapping COMMAND_9 = key("command_9", GLFW.GLFW_KEY_PAGE_UP);
    public static final KeyMapping COMMAND_10 = key("command_10", GLFW.GLFW_KEY_PAGE_DOWN);
    public static final KeyMapping COMMAND_11 = key("command_11", GLFW.GLFW_KEY_HOME);
    public static final KeyMapping COMMAND_12 = key("command_12", GLFW.GLFW_KEY_END);
    public static final KeyMapping COMMAND_13 = key("command_13", GLFW.GLFW_KEY_INSERT);
    public static final KeyMapping COMMAND_14 = key("command_14", GLFW.GLFW_KEY_DELETE);
    public static final KeyMapping COMMAND_15 = key("command_15", GLFW.GLFW_KEY_O);
    public static final KeyMapping COMMAND_16 = key("command_16", GLFW.GLFW_KEY_I);

    /** The commands in order: the command number minus one is the rank in this list. */
    public static final List<KeyMapping> COMMANDS = List.of(COMMAND_1, COMMAND_2, COMMAND_3, COMMAND_4, COMMAND_5,
            COMMAND_6, COMMAND_7, COMMAND_8, COMMAND_9, COMMAND_10, COMMAND_11, COMMAND_12, COMMAND_13, COMMAND_14,
            COMMAND_15, COMMAND_16);

    // Pitch, roll and yaw, for the seats that declare them in `controls`: the numeric keypad, like a stick.
    public static final KeyMapping PITCH_UP = key("pitch_up", GLFW.GLFW_KEY_KP_2);
    public static final KeyMapping PITCH_DOWN = key("pitch_down", GLFW.GLFW_KEY_KP_8);
    public static final KeyMapping ROLL_LEFT = key("roll_left", GLFW.GLFW_KEY_KP_4);
    public static final KeyMapping ROLL_RIGHT = key("roll_right", GLFW.GLFW_KEY_KP_6);
    public static final KeyMapping YAW_LEFT = key("yaw_left", GLFW.GLFW_KEY_KP_7);
    public static final KeyMapping YAW_RIGHT = key("yaw_right", GLFW.GLFW_KEY_KP_9);

    /** Held: the mouse turns the camera instead of the seat's axis. */
    public static final KeyMapping FREE_LOOK = key("free_look", GLFW.GLFW_KEY_LEFT_ALT);
    /** Pressed: steps through the mouse modes a seat offers. */
    public static final KeyMapping MOUSE_MODE = key("mouse_mode", GLFW.GLFW_KEY_Z);
    /** Pressed: brings the cursor of the "stick" mouse mode back to the middle of its circle. */
    public static final KeyMapping MOUSE_CENTER = key("mouse_center", GLFW.GLFW_KEY_V);
    // --8<-- [end:keys]

    /**
     * A second set of keys, for {@link ExampleMouseButtons}: the side buttons of the mouse, bound to gears. Nothing
     * obliges a mod to provide only one provider; AXION merges them all.
     */
    public static final KeyMapping GEAR_UP_BUTTON = new KeyMapping("key.example_addon.gear_up_button",
            KeyConflictContext.IN_GAME, InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_5, CATEGORY);
    /** The other side button, for a gear down. */
    public static final KeyMapping GEAR_DOWN_BUTTON = new KeyMapping("key.example_addon.gear_down_button",
            KeyConflictContext.IN_GAME, InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_4, CATEGORY);

    private ExampleKeys() {}

    private static KeyMapping key(String name, int code) {
        return new KeyMapping("key.example_addon." + name, KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, code,
                CATEGORY);
    }

    // --8<-- [start:register]
    /**
     * Declares the keys to the game. Forge only accepts keys at startup, which is why AXION's commands are generic: a
     * definition says what each does, long after this event.
     *
     * @param event the key registration
     */
    @SubscribeEvent
    public static void register(RegisterKeyMappingsEvent event) {
        event.register(GEAR_UP);
        event.register(GEAR_DOWN);
        COMMANDS.forEach(event::register);
        event.register(PITCH_UP);
        event.register(PITCH_DOWN);
        event.register(ROLL_LEFT);
        event.register(ROLL_RIGHT);
        event.register(YAW_LEFT);
        event.register(YAW_RIGHT);
        event.register(FREE_LOOK);
        event.register(MOUSE_MODE);
        event.register(MOUSE_CENTER);
        event.register(GEAR_UP_BUTTON);
        event.register(GEAR_DOWN_BUTTON);
    }
    // --8<-- [end:register]
}
