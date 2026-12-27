package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1242 (ADR-183 D3) : les rejeux du gel et ceux de sa réouverture ne se confondent pas. */
class RejeuxDuGelTest {

    @Test
    @DisplayName("T-1242 : la passe rouge du 2026-12-27, deux corrections reçues au tick de la réouverture")
    void deuxCorrectionsALaReouverture() {
        // Passe 5 : un rejeu avant le gel, aucun pendant, les corrections des ticks 963 et 964 reçues au tick 146.
        RejeuxDuGel gel = new RejeuxDuGel();
        gel.ferme(1, 56);
        gel.ferme(1, 57);
        gel.ferme(1, 58);
        gel.rouvre(3, 60);
        assertEquals(0, gel.pendant());
        assertEquals(2, gel.aLaReouverture());
        assertEquals(2, gel.recuesALaReouverture());
        assertTrue(gel.tenu());
    }

    @Test
    @DisplayName("T-1242 : une correction rejouée pendant le gel échoue, même une seule")
    void rejeuPendantLeGel() {
        RejeuxDuGel gel = new RejeuxDuGel();
        gel.ferme(1, 56);
        gel.ferme(2, 57);
        gel.rouvre(3, 58);
        assertEquals(1, gel.pendant());
        assertFalse(gel.tenu(), "l'ancien verdict, à un rejeu près, ne disait pas quand il avait eu lieu");
    }

    @Test
    @DisplayName("T-1242 : plus de rejeux que de corrections reçues, ou jamais rouverte : échec")
    void reouvertureFautive() {
        RejeuxDuGel gel = new RejeuxDuGel();
        assertFalse(gel.tenu(), "jamais fermée");
        gel.ferme(1, 56);
        assertFalse(gel.tenu(), "jamais rouverte");
        gel.rouvre(3, 57);
        assertFalse(gel.tenu());
    }
}
