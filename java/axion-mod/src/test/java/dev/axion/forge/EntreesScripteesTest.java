package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.input.InputAction;
import dev.axion.api.input.InputFrame;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Les entrées que les essais et les films jouent : mêmes gestes qu'une touche, rapportés par l'API publique. */
class EntreesScripteesTest {

    @AfterEach
    void relacher() {
        EntreesScriptees.relacher();
    }

    private static InputFrame lire() {
        InputFrame frame = new InputFrame();
        EntreesScriptees.FOURNISSEUR.read(frame);
        return frame;
    }

    @Test
    @DisplayName("neutre tant qu'aucun scénario n'y touche")
    void neutre() {
        InputFrame frame = lire();
        assertEquals(0, frame.held());
        assertEquals(0, frame.presses(InputAction.GEAR_UP));
        assertEquals(0f, frame.pitch());
        assertFalse(frame.freeLook());
    }

    @Test
    @DisplayName("une commande tenue le reste à chaque lecture jusqu'à ce qu'on la relâche")
    void commandeTenue() {
        EntreesScriptees.tenir(1, true);
        EntreesScriptees.tenir(16, true);
        assertEquals((1 << 0) | (1 << 15), lire().held());
        assertEquals((1 << 0) | (1 << 15), lire().held(), "tenue d'un tick à l'autre");
        EntreesScriptees.tenir(1, false);
        assertEquals(1 << 15, lire().held());
        assertThrows(IllegalArgumentException.class, () -> EntreesScriptees.tenir(0, true));
        assertThrows(IllegalArgumentException.class, () -> EntreesScriptees.tenir(17, true));
    }

    @Test
    @DisplayName("un appui se rapporte une seule fois, et plusieurs appuis dans un tick se comptent")
    void appuis() {
        EntreesScriptees.presser(InputAction.GEAR_UP);
        EntreesScriptees.presser(InputAction.GEAR_UP);
        EntreesScriptees.presser(InputAction.MOUSE_MODE);
        InputFrame first = lire();
        assertEquals(2, first.presses(InputAction.GEAR_UP));
        assertEquals(1, first.presses(InputAction.MOUSE_MODE));
        assertEquals(0, first.presses(InputAction.GEAR_DOWN));
        InputFrame second = lire();
        assertEquals(0, second.presses(InputAction.GEAR_UP), "le tick suivant n'a plus l'appui");
        assertEquals(0, second.presses(InputAction.MOUSE_MODE));
    }

    @Test
    @DisplayName("tangage, roulis, lacet et regard libre se tiennent jusqu'à ce qu'on les rende")
    void assiette() {
        EntreesScriptees.tangage(1f);
        EntreesScriptees.roulis(-1f);
        EntreesScriptees.lacet(0.5f);
        EntreesScriptees.regardLibre(true);
        InputFrame frame = lire();
        assertEquals(1f, frame.pitch());
        assertEquals(-1f, frame.roll());
        assertEquals(0.5f, frame.yaw());
        assertTrue(frame.freeLook());
        EntreesScriptees.regardLibre(false);
        EntreesScriptees.tangage(0f);
        frame = lire();
        assertFalse(frame.freeLook());
        assertEquals(0f, frame.pitch());
        assertEquals(-1f, frame.roll(), "ce qu'on n'a pas rendu reste tenu");
    }

    @Test
    @DisplayName("relacher remet tout au neutre, appuis en attente compris")
    void relacher_tout() {
        EntreesScriptees.tenir(3, true);
        EntreesScriptees.presser(InputAction.GEAR_DOWN);
        EntreesScriptees.lacet(1f);
        EntreesScriptees.relacher();
        InputFrame frame = lire();
        assertEquals(0, frame.held());
        assertEquals(0, frame.presses(InputAction.GEAR_DOWN));
        assertEquals(0f, frame.yaw());
    }
}
