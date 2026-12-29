package dev.axion.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CAP-122 (ADR-230 D4), T-1305 : le curseur dans son cercle, et le manche qu'il est. */
class StickCursorTest {

    @Test
    @DisplayName("T-1305 : l'écart au centre est la position du manche ; le curseur reste où on le laisse")
    void position() {
        StickCursor curseur = new StickCursor();
        assertEquals(new StickCursor.Position(0, 0), curseur.stick(0));
        curseur.move(0.5, -0.25);
        curseur.relax(0);
        assertEquals(new StickCursor.Position(0.5, -0.25), curseur.shown());
        assertEquals(new StickCursor.Position(0.5, -0.25), curseur.stick(0));
        curseur.center();
        assertEquals(new StickCursor.Position(0, 0), curseur.shown());
    }

    @Test
    @DisplayName("T-1305 : il ne sort pas du cercle, glisse le long du bord, et en revient aussitôt")
    void bord() {
        StickCursor curseur = new StickCursor();
        curseur.move(40, 0);
        assertEquals(1, curseur.shown().x());
        curseur.move(0, 1);
        assertEquals(Math.sqrt(0.5), curseur.shown().x(), 1e-12);
        assertEquals(Math.sqrt(0.5), curseur.shown().y(), 1e-12);
        for (int coup = 0; coup < 500; coup++) {
            curseur.move(Math.sin(coup * 1.7), Math.cos(coup * 2.3));
            StickCursor.Position vu = curseur.shown();
            assertTrue(Math.hypot(vu.x(), vu.y()) <= 1 + 1e-12);
        }
        curseur.center();
        curseur.move(5, 0);
        curseur.move(-0.25, 0);
        assertEquals(0.75, curseur.shown().x(), 1e-12, "le mouvement passé contre le bord ne se rattrape pas");
        curseur.move(Double.NaN, 1);
        assertEquals(0.75, curseur.shown().x(), 1e-12);
    }

    @Test
    @DisplayName("T-1305 : la zone morte rend zéro, puis le manche repart de zéro et vaut un au bord")
    void zoneMorte() {
        StickCursor curseur = new StickCursor();
        curseur.move(0, 0.1);
        assertEquals(new StickCursor.Position(0, 0), curseur.stick(0.2));
        curseur.move(0, 0.1);
        assertEquals(0, curseur.stick(0.2).y(), 1e-9);
        curseur.move(0, 0.4);
        assertEquals(0.5, curseur.stick(0.2).y(), 1e-12);
        curseur.move(0, 3);
        assertEquals(1, curseur.stick(0.2).y(), 1e-12);
    }

    @Test
    @DisplayName("T-1305 : avec un retour, il rejoint le centre à sa vitesse et s'y arrête")
    void retour() {
        StickCursor curseur = new StickCursor();
        curseur.move(0.6, 0.8);
        curseur.relax(0.25);
        assertEquals(0.45, curseur.shown().x(), 1e-12);
        assertEquals(0.6, curseur.shown().y(), 1e-12);
        curseur.relax(2);
        assertEquals(new StickCursor.Position(0, 0), curseur.shown());
    }
}
