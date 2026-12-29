package dev.axion.api.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** L'API d'entrées : ce qu'une trame dit, ses bornes et sa fusion. Logique pure, sans Minecraft. */
class InputFrameTest {

    @Test
    @DisplayName("une trame neuve est neutre")
    void neutre() {
        InputFrame frame = new InputFrame();
        assertEquals(0, frame.held());
        for (InputAction action : InputAction.values()) {
            assertEquals(0, frame.presses(action), action.name());
        }
        assertEquals(0f, frame.pitch());
        assertEquals(0f, frame.roll());
        assertEquals(0f, frame.yaw());
        assertFalse(frame.freeLook());
    }

    @Test
    @DisplayName("les seize commandes tiennent chacune leur bit : la commande 1 est le bit 0")
    void bits() {
        InputFrame frame = new InputFrame();
        for (int command = 1; command <= InputFrame.COMMANDS; command++) {
            InputFrame one = new InputFrame().hold(command);
            assertEquals(1 << (command - 1), one.held(), "commande " + command);
            assertTrue(one.isHeld(command));
            assertFalse(one.isHeld(command == 1 ? 2 : 1));
            frame.hold(command);
        }
        assertEquals(0xFFFF, frame.held());
    }

    @Test
    @DisplayName("une commande hors de 1 à 16 est refusée, et la trame garde ce qu'elle avait")
    void commandeHorsBornes() {
        InputFrame frame = new InputFrame().hold(3);
        assertThrows(IllegalArgumentException.class, () -> frame.hold(0));
        assertThrows(IllegalArgumentException.class, () -> frame.hold(17));
        assertThrows(IllegalArgumentException.class, () -> frame.hold(-1));
        assertEquals(1 << 2, frame.held());
        assertFalse(frame.isHeld(0));
        assertFalse(frame.isHeld(17));
    }

    @Test
    @DisplayName("un masque ne tient que les seize commandes : les bits au-delà s'ignorent")
    void masque() {
        InputFrame frame = new InputFrame().holdAll(0xFFFF_0005);
        assertEquals(0x0005, frame.held());
        assertEquals(0x0007, frame.holdAll(0b10).held(), "en plus de ce qui est déjà tenu");
    }

    @Test
    @DisplayName("les appuis s'ajoutent, sont bornés, et un nombre négatif est refusé")
    void appuis() {
        InputFrame frame = new InputFrame();
        frame.press(InputAction.GEAR_UP).press(InputAction.GEAR_UP, 2).press(InputAction.GEAR_DOWN, 0);
        assertEquals(3, frame.presses(InputAction.GEAR_UP));
        assertEquals(0, frame.presses(InputAction.GEAR_DOWN));
        frame.press(InputAction.MOUSE_MODE, Integer.MAX_VALUE).press(InputAction.MOUSE_MODE, Integer.MAX_VALUE);
        assertEquals(InputFrame.MAX_PRESSES, frame.presses(InputAction.MOUSE_MODE), "sans débordement d'entier");
        assertThrows(IllegalArgumentException.class, () -> frame.press(InputAction.MOUSE_CENTER, -1));
        assertEquals(0, frame.presses(InputAction.MOUSE_CENTER));
    }

    @Test
    @DisplayName("l'assiette est ramenée dans [-1, 1], et un axe qui n'est pas fini est refusé")
    void assiette() {
        InputFrame frame = new InputFrame().pitch(3f).roll(-7f).yaw(0.25f);
        assertEquals(1f, frame.pitch());
        assertEquals(-1f, frame.roll());
        assertEquals(0.25f, frame.yaw());
        assertThrows(IllegalArgumentException.class, () -> frame.pitch(Float.NaN));
        assertThrows(IllegalArgumentException.class, () -> frame.roll(Float.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> frame.yaw(Float.NEGATIVE_INFINITY));
        assertEquals(1f, frame.pitch(), "l'échec n'a rien changé");
    }

    @Test
    @DisplayName("la fusion : OU des commandes, somme des appuis, somme bornée des axes, OU du regard libre")
    void fusion() {
        InputFrame a = new InputFrame().hold(1).hold(5).press(InputAction.GEAR_UP, 2).pitch(0.75f).roll(-0.5f);
        InputFrame b = new InputFrame().hold(5).hold(16).press(InputAction.GEAR_UP).press(InputAction.GEAR_DOWN)
                .pitch(0.75f).roll(0.25f).freeLook(true);
        InputFrame merged = new InputFrame().merge(a).merge(b);
        assertEquals((1 << 0) | (1 << 4) | (1 << 15), merged.held());
        assertEquals(3, merged.presses(InputAction.GEAR_UP));
        assertEquals(1, merged.presses(InputAction.GEAR_DOWN));
        assertEquals(1f, merged.pitch(), "0,75 + 0,75 est ramené à 1");
        assertEquals(-0.25f, merged.roll());
        assertEquals(0f, merged.yaw());
        assertTrue(merged.freeLook());
        assertEquals((1 << 0) | (1 << 4), a.held(), "la trame fusionnée ne change pas");
        assertFalse(a.freeLook());
    }

    @Test
    @DisplayName("deux touches opposées d'un fournisseur et d'un autre s'annulent")
    void axesOpposes() {
        InputFrame merged = new InputFrame().merge(new InputFrame().pitch(1f)).merge(new InputFrame().pitch(-1f));
        assertEquals(0f, merged.pitch());
    }

    @Test
    @DisplayName("clear remet la trame au neutre, pour qu'un fournisseur la réemploie")
    void vider() {
        InputFrame frame = new InputFrame().hold(2).press(InputAction.MOUSE_CENTER, 4).pitch(1f).roll(1f).yaw(1f)
                .freeLook(true);
        frame.clear();
        assertEquals(0, frame.held());
        assertEquals(0, frame.presses(InputAction.MOUSE_CENTER));
        assertEquals(0f, frame.pitch() + frame.roll() + frame.yaw());
        assertFalse(frame.freeLook());
    }
}
