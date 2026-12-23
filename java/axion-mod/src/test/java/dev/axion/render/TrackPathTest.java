package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.render.TrackPath.Circle;
import dev.axion.render.TrackPath.Point;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Le tracé d'une chenille (ADR-217 D6.2) : tangentes, arcs, cercles que la bande ne touche pas, tendeur. */
class TrackPathTest {

    @Test
    void deuxCerclesFontUnStade() {
        TrackPath path = TrackPath.wrap(List.of(new Circle(-2, 0, 1), new Circle(2, 0, 1)));
        assertNotNull(path);
        assertEquals(8 + 2 * Math.PI, path.length(), 1e-9);
        // Le brin du haut avance : au point le plus haut, la tangente regarde vers l'avant (angle 0).
        boolean found = false;
        for (double s = 0; s < path.length(); s += 0.01) {
            Point p = path.at(s);
            if (Math.abs(p.y() - 1.0) < 1e-6 && Math.abs(p.f()) < 0.02) {
                assertEquals(0.0, p.angle(), 1e-9);
                found = true;
            }
        }
        assertTrue(found, "le brin du haut passe à y = 1");
        // Le brin du bas recule : angle π (ou -π).
        for (double s = 0; s < path.length(); s += 0.01) {
            Point p = path.at(s);
            if (Math.abs(p.y() + 1.0) < 1e-6 && Math.abs(p.f()) < 0.02) {
                assertEquals(Math.PI, Math.abs(p.angle()), 1e-9);
            }
        }
    }

    @Test
    void laBandeEstContinue() {
        TrackPath path = TrackPath.wrap(List.of(new Circle(-2, 0.3, 0.45), new Circle(2, 0.3, 0.4),
                new Circle(-1, 0.0, 0.3), new Circle(0, 0.0, 0.3), new Circle(1, 0.0, 0.3), new Circle(0, 0.75, 0.1)));
        assertNotNull(path);
        double step = 0.005;
        Point before = path.at(0);
        for (double s = step; s < path.length(); s += step) {
            Point now = path.at(s);
            assertEquals(step, Math.hypot(now.f() - before.f(), now.y() - before.y()), 2e-3, "continuité à s = " + s);
            before = now;
        }
        Point end = path.at(path.length() - 1e-9);
        Point start = path.at(0);
        assertEquals(start.f(), end.f(), 1e-6);
        assertEquals(start.y(), end.y(), 1e-6);
    }

    @Test
    void unGaletRemonteQueLaBandeNeToucheplusEstEcarte() {
        // Trois galets dont celui du milieu est remonté de 0,3 : une bande tendue passe sous les deux autres, sans lui.
        List<Circle> circles = List.of(new Circle(-2, 0.3, 0.4), new Circle(2, 0.3, 0.4), new Circle(-1, 0.0, 0.3),
                new Circle(0, 0.3, 0.3), new Circle(1, 0.0, 0.3));
        TrackPath path = TrackPath.wrap(circles);
        assertNotNull(path);
        assertEquals(4, path.wrapped().size(), "le galet remonté est écarté");
        assertTrue(path.wrapped().stream().noneMatch(c -> c.f() == 0.0));
    }

    @Test
    void leTendeurRetrouveLaLongueur() {
        List<Circle> circles = List.of(new Circle(-2, 0.3, 0.45), new Circle(2, 0.3, 0.4), new Circle(-1, 0.0, 0.3),
                new Circle(0, 0.0, 0.3), new Circle(1, 0.0, 0.3));
        double rest = TrackPath.wrap(circles).length();
        // Un galet monte de 5 cm : la bande raccourcit ; le tendeur (cercle 1) s'avance pour la retendre.
        List<Circle> pressed = new java.util.ArrayList<>(circles);
        pressed.set(3, new Circle(0, 0.15, 0.3));
        pressed.set(2, new Circle(-1, 0.15, 0.3));
        pressed.set(4, new Circle(1, 0.15, 0.3));
        double shorter = TrackPath.wrap(pressed).length();
        assertTrue(shorter < rest);
        double back = TrackPath.tension(pressed, 1, 1, 0, 0.3, rest);
        assertTrue(back > 0, "il s'avance");
        List<Circle> tensed = new java.util.ArrayList<>(pressed);
        tensed.set(1, new Circle(2 + back, 0.3, 0.4));
        assertEquals(rest, TrackPath.wrap(tensed).length(), 1e-6);
        // Course trop courte : il va au bout.
        assertEquals(0.01, TrackPath.tension(pressed, 1, 1, 0, 0.01, rest), 1e-12);
    }
}
