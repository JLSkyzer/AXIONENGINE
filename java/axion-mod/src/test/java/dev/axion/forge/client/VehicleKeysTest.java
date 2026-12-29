package dev.axion.forge.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.KeyMapping;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

/** ADR-208 D3, tranche 3 : les touches des commandes 9 à 16 et des trois axes de vol, et leurs libellés. */
class VehicleKeysTest {

    /** Les touches de conduite du jeu : déplacement, saut, descente, course. */
    private static final Set<Integer> CONDUITE = Set.of(GLFW.GLFW_KEY_W, GLFW.GLFW_KEY_A, GLFW.GLFW_KEY_S,
            GLFW.GLFW_KEY_D, GLFW.GLFW_KEY_SPACE, GLFW.GLFW_KEY_LEFT_SHIFT, GLFW.GLFW_KEY_LEFT_CONTROL,
            GLFW.GLFW_KEY_UP, GLFW.GLFW_KEY_DOWN, GLFW.GLFW_KEY_LEFT, GLFW.GLFW_KEY_RIGHT);

    /**
     * Les touches que Minecraft 1.20.1 prend par défaut en jeu ({@code net.minecraft.client.Options}), hors celles de
     * conduite et les chiffres de la barre d'objets, puis celles qu'il lit sans les déclarer.
     */
    private static final Set<Integer> JEU = Set.of(GLFW.GLFW_KEY_E, GLFW.GLFW_KEY_F, GLFW.GLFW_KEY_Q, GLFW.GLFW_KEY_T,
            GLFW.GLFW_KEY_P, GLFW.GLFW_KEY_L, GLFW.GLFW_KEY_C, GLFW.GLFW_KEY_X, GLFW.GLFW_KEY_SLASH, GLFW.GLFW_KEY_TAB,
            GLFW.GLFW_KEY_ESCAPE, GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_F1, GLFW.GLFW_KEY_F2, GLFW.GLFW_KEY_F3,
            GLFW.GLFW_KEY_F5, GLFW.GLFW_KEY_F11);

    private static List<KeyMapping> vol() {
        return List.of(VehicleKeys.PITCH_UP, VehicleKeys.PITCH_DOWN, VehicleKeys.ROLL_LEFT, VehicleKeys.ROLL_RIGHT,
                VehicleKeys.YAW_LEFT, VehicleKeys.YAW_RIGHT);
    }

    @Test
    @DisplayName("T-1184 : seize commandes, chacune sur sa touche, aucune prise par le jeu ni par une autre d'AXION")
    void commandes() {
        assertEquals(16, VehicleKeys.COMMANDS.size());
        int[] attendues = {GLFW.GLFW_KEY_G, GLFW.GLFW_KEY_H, GLFW.GLFW_KEY_J, GLFW.GLFW_KEY_K, GLFW.GLFW_KEY_Y,
            GLFW.GLFW_KEY_U, GLFW.GLFW_KEY_B, GLFW.GLFW_KEY_N, GLFW.GLFW_KEY_PAGE_UP, GLFW.GLFW_KEY_PAGE_DOWN,
            GLFW.GLFW_KEY_HOME, GLFW.GLFW_KEY_END, GLFW.GLFW_KEY_INSERT, GLFW.GLFW_KEY_DELETE, GLFW.GLFW_KEY_O,
            GLFW.GLFW_KEY_I};
        Set<Integer> prises = new HashSet<>(List.of(VehicleKeys.GEAR_UP.getDefaultKey().getValue(),
                VehicleKeys.GEAR_DOWN.getDefaultKey().getValue(), VehicleKeys.FREE_LOOK.getDefaultKey().getValue()));
        vol().forEach(key -> prises.add(key.getDefaultKey().getValue()));
        for (int rank = 0; rank < 16; rank++) {
            KeyMapping commande = VehicleKeys.COMMANDS.get(rank);
            assertEquals("key.axion.command_" + (rank + 1), commande.getName());
            int touche = commande.getDefaultKey().getValue();
            assertEquals(attendues[rank], touche, commande.getName());
            assertFalse(CONDUITE.contains(touche) || JEU.contains(touche), commande.getName() + " prend une touche du jeu");
            assertTrue(prises.add(touche), commande.getName() + " prend une touche déjà prise par AXION");
        }
    }

    @Test
    @DisplayName("les touches de tangage, roulis et lacet ne prennent ni une touche de conduite ni une touche d'AXION")
    void sansConflit() {
        List<KeyMapping> autres = new ArrayList<>(VehicleKeys.COMMANDS);
        autres.add(VehicleKeys.GEAR_UP);
        autres.add(VehicleKeys.GEAR_DOWN);
        Set<InputConstants.Key> prises = new HashSet<>();
        autres.forEach(key -> prises.add(key.getDefaultKey()));
        List<KeyMapping> libres = new ArrayList<>(vol());
        libres.add(VehicleKeys.FREE_LOOK);
        libres.add(VehicleKeys.MOUSE_MODE);
        libres.add(VehicleKeys.MOUSE_CENTER);
        for (KeyMapping key : libres) {
            InputConstants.Key touche = key.getDefaultKey();
            assertFalse(InputConstants.UNKNOWN.equals(touche), key.getName());
            assertFalse(CONDUITE.contains(touche.getValue()), key.getName() + " prend une touche de conduite");
            assertFalse(JEU.contains(touche.getValue()), key.getName() + " prend une touche du jeu");
            assertTrue(prises.add(touche), key.getName() + " prend une touche déjà prise");
        }
    }

    @Test
    @DisplayName("chaque touche a son libellé en français et en anglais")
    void libelles() throws IOException {
        List<KeyMapping> toutes = new ArrayList<>(VehicleKeys.COMMANDS);
        toutes.addAll(vol());
        toutes.add(VehicleKeys.FREE_LOOK);
        toutes.add(VehicleKeys.MOUSE_MODE);
        toutes.add(VehicleKeys.MOUSE_CENTER);
        for (String langue : new String[] {"fr_fr", "en_us"}) {
            try (InputStream flux = VehicleKeysTest.class.getResourceAsStream("/assets/axion/lang/" + langue + ".json")) {
                assertNotNull(flux, langue);
                JsonObject libelles = JsonParser.parseReader(new InputStreamReader(flux, StandardCharsets.UTF_8))
                        .getAsJsonObject();
                for (KeyMapping key : toutes) {
                    assertTrue(libelles.has(key.getName()), langue + " : " + key.getName());
                }
            }
        }
    }
}
