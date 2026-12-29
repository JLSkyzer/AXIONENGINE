package dev.axion.forge.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.axion.AxionMod;
import dev.axion.seat.VehicleInput;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

/**
 * Les touches de boîte d'un véhicule (ADR-159 D6) : monter et descendre d'un rapport, pour une boîte
 * {@code manual} ; les seize commandes génériques (ADR-163 D2, ADR-208 D3), que les {@code bindings} d'un siège lient à
 * des variables et ses {@code axes} à des leviers ; et le tangage, le roulis et le lacet des sièges qui les déclarent
 * dans {@code controls} (ADR-208 D3). Réassignables dans les options du jeu ; le reste de la conduite passe par les
 * touches de déplacement du joueur. Forge n'accepte de touche qu'au démarrage, avant que les definitions n'arrivent :
 * les commandes sont donc génériques, et chaque definition dit ce qu'elle en fait. La touche « regard libre » rend à
 * la caméra la souris qu'un axe tient (ADR-208 D4).
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class VehicleKeys {

    /** Catégorie des touches d'AXION dans les options. */
    static final String CATEGORY = "key.categories.axion";

    /** Rapport supérieur. */
    public static final KeyMapping GEAR_UP = new KeyMapping(
            "key.axion.gear_up", KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_R, CATEGORY);

    /** Rapport inférieur. */
    public static final KeyMapping GEAR_DOWN = new KeyMapping(
            "key.axion.gear_down", KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F, CATEGORY);

    /**
     * Touches par défaut des seize commandes : 1 à 8 (ADR-163 Q1) sur G, H, J, K, Y, U, B, N ; 9 à 14 sur les paires du
     * bloc de navigation — page haut et bas, début et fin, insérer et supprimer —, 15 et 16 sur O et I. Toutes libres
     * dans le jeu de base, où elles ne servent que dans un écran.
     */
    private static final int[] COMMAND_KEYS = {
        GLFW.GLFW_KEY_G, GLFW.GLFW_KEY_H, GLFW.GLFW_KEY_J, GLFW.GLFW_KEY_K,
        GLFW.GLFW_KEY_Y, GLFW.GLFW_KEY_U, GLFW.GLFW_KEY_B, GLFW.GLFW_KEY_N,
        GLFW.GLFW_KEY_PAGE_UP, GLFW.GLFW_KEY_PAGE_DOWN, GLFW.GLFW_KEY_HOME, GLFW.GLFW_KEY_END,
        GLFW.GLFW_KEY_INSERT, GLFW.GLFW_KEY_DELETE, GLFW.GLFW_KEY_O, GLFW.GLFW_KEY_I,
    };

    /** Les commandes génériques 1 à 16 (ADR-163 D2, ADR-208 D3), au rang {@code commande - 1}. */
    public static final List<KeyMapping> COMMANDS = commands();

    private static List<KeyMapping> commands() {
        List<KeyMapping> commands = new ArrayList<>(COMMAND_KEYS.length);
        for (int rank = 0; rank < COMMAND_KEYS.length; rank++) {
            commands.add(new KeyMapping("key.axion.command_" + (rank + 1), KeyConflictContext.IN_GAME,
                    InputConstants.Type.KEYSYM, COMMAND_KEYS[rank], CATEGORY));
        }
        return List.copyOf(commands);
    }

    /** Tangage nez en haut : le pavé numérique, que le jeu de base laisse libre, comme un manche tiré (2). */
    public static final KeyMapping PITCH_UP = keypad("pitch_up", GLFW.GLFW_KEY_KP_2);

    /** Tangage nez en bas. */
    public static final KeyMapping PITCH_DOWN = keypad("pitch_down", GLFW.GLFW_KEY_KP_8);

    /** Roulis à gauche. */
    public static final KeyMapping ROLL_LEFT = keypad("roll_left", GLFW.GLFW_KEY_KP_4);

    /** Roulis à droite. */
    public static final KeyMapping ROLL_RIGHT = keypad("roll_right", GLFW.GLFW_KEY_KP_6);

    /** Lacet à gauche. */
    public static final KeyMapping YAW_LEFT = keypad("yaw_left", GLFW.GLFW_KEY_KP_7);

    /** Lacet à droite. */
    public static final KeyMapping YAW_RIGHT = keypad("yaw_right", GLFW.GLFW_KEY_KP_9);

    /** Regard libre (ADR-208 D4) : tenue, la souris tourne la caméra au lieu de l'axe. Alt gauche, libre au jeu. */
    public static final KeyMapping FREE_LOOK = new KeyMapping(
            "key.axion.free_look", KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_ALT,
            CATEGORY);

    /** Mode de la souris (ADR-230) : fait défiler ceux que le siège propose. Z, libre au jeu. */
    public static final KeyMapping MOUSE_MODE = new KeyMapping(
            "key.axion.mouse_mode", KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_Z, CATEGORY);

    /** Recentrage du manche à la souris (ADR-230) : le curseur revient au milieu de son cercle. V, libre au jeu. */
    public static final KeyMapping MOUSE_CENTER = new KeyMapping(
            "key.axion.mouse_center", KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_V,
            CATEGORY);

    private static KeyMapping keypad(String name, int key) {
        return new KeyMapping("key.axion." + name, KeyConflictContext.IN_GAME, InputConstants.Type.KEYSYM, key,
                CATEGORY);
    }

    private VehicleKeys() {}

    /**
     * Déclare les touches au jeu.
     *
     * @param event enregistrement des touches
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
    }

    /** {@return le tangage que ses touches tiennent, positif nez en haut} */
    static float pitch() {
        return VehicleInput.ofKeyPair(PITCH_UP.isDown(), PITCH_DOWN.isDown());
    }

    /** {@return le roulis que ses touches tiennent, positif à droite} */
    static float roll() {
        return VehicleInput.ofKeyPair(ROLL_RIGHT.isDown(), ROLL_LEFT.isDown());
    }

    /** {@return le lacet que ses touches tiennent, positif à droite} */
    static float yaw() {
        return VehicleInput.ofKeyPair(YAW_RIGHT.isDown(), YAW_LEFT.isDown());
    }

    /** {@return les commandes tenues, un bit par commande : le bit 0 pour la commande 1} */
    static int heldCommands() {
        int held = 0;
        for (int rank = 0; rank < COMMANDS.size(); rank++) {
            if (COMMANDS.get(rank).isDown()) {
                held |= 1 << rank;
            }
        }
        return held;
    }

    /**
     * {@return le nombre d'appuis sur une touche depuis le dernier appel}
     *
     * @param key la touche
     */
    static int presses(KeyMapping key) {
        int presses = 0;
        while (key.consumeClick()) {
            presses++;
        }
        return presses;
    }
}
