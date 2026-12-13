package dev.axion.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.entity.ControllerRunner;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-204 D10 : les flèches de l'overlay {@code forces}, au monde, de la couleur du mod qui les a posées. */
class ForceArrowsTest {

    /** Deux corps : la racine à (0, 64, 0) sans rotation, le second à (5, 64, 0) tourné d'un quart de tour autour de Y. */
    private static final double S = Math.sqrt(0.5);

    private static final double[] POSES = {0, 64, 0, 0, 0, 0, 1, 5, 64, 0, 0, S, 0, S};

    private static void proche(double[] attendu, double[] mesure, String quoi) {
        for (int axe = 0; axe < 3; axe++) {
            assertEquals(attendu[axe], mesure[axe], 1e-6, quoi + " [" + axe + "]");
        }
    }

    @Test
    @DisplayName("D10 : la longueur dit l'intensité, nulle à zéro, la moitié à 500 N, saturée à 3 blocs")
    void laLongueur() {
        assertEquals(0.0, ForceArrows.length(0.0));
        assertEquals(1.5, ForceArrows.length(500.0), 1e-12);
        assertTrue(ForceArrows.length(1e9) < 3.0 && ForceArrows.length(1e9) > 2.99);
        assertTrue(ForceArrows.length(100) < ForceArrows.length(200), "croissante");
        assertEquals(0.0, ForceArrows.length(Double.NaN));
    }

    @Test
    @DisplayName("D10 : une force locale tourne avec son corps, part de son point ; un couple part de l'origine")
    void lesForcesDesControleurs() {
        List<ForceArrows.Arrow> fleches = ForceArrows.ofControllers(POSES, List.of(
                new ControllerRunner.Force("grue:maintien", "grue", 1, true, new float[] {500, 0, 0},
                        new float[] {0, 0, 1}, new float[3]),
                new ControllerRunner.Force("grue:maintien", "grue", ControllerRunner.ROOT_BODY, false,
                        new float[3], null, new float[] {0, 500, 0}),
                new ControllerRunner.Force("grue:maintien", "grue", 7, false, new float[] {1, 0, 0}, null,
                        new float[3])));
        assertEquals(2, fleches.size(), "un corps sans pose n'a pas de flèche ; un vecteur nul non plus");
        ForceArrows.Arrow force = fleches.get(0);
        // Le +Z local du second corps est son +X au monde ; son +X local est le −Z du monde.
        proche(new double[] {6, 64, 0}, force.from(), "le point d'application");
        proche(new double[] {6, 64, -1.5}, force.to(), "la pointe, tournée, à 1,5 bloc");
        assertEquals("grue", force.label());
        assertEquals(ForceArrows.colorOf("grue"), force.rgb());
        ForceArrows.Arrow couple = fleches.get(1);
        proche(new double[] {0, 64, 0}, couple.from(), "le couple part de l'origine du corps racine");
        proche(new double[] {0, 65.5, 0}, couple.to(), "le long de son axe");
        assertTrue(couple.label().startsWith("grue"));
        assertTrue(ForceArrows.ofControllers(null, List.of()).isEmpty());
    }

    @Test
    @DisplayName("D10 : la poussée d'un propulseur, à son node, le long de son axe, du côté où il pousse")
    void laPoussee() {
        double[] quart = {0, S, 0, S};
        ForceArrows.Arrow avant = ForceArrows.ofThruster(new double[] {1, 2, 3}, quart, new double[] {0, 0, -1}, 0.5,
                "tuyere");
        proche(new double[] {1, 2, 3}, avant.from(), "au node");
        proche(new double[] {0, 2, 3}, avant.to(), "−Z tourné d'un quart de tour autour de Y : −X, un bloc à mi-niveau");
        assertEquals(ForceArrows.THRUST_COLOR, avant.rgb());
        assertEquals("poussée tuyere", avant.label());
        ForceArrows.Arrow arriere = ForceArrows.ofThruster(new double[] {1, 2, 3}, quart, new double[] {0, 0, -1}, -1.0,
                "tuyere");
        proche(new double[] {3, 2, 3}, arriere.to(), "en inverse, de l'autre côté");
        assertNull(ForceArrows.ofThruster(new double[3], quart, new double[] {0, 0, -1}, 0.0, "t"), "éteint, rien");
    }

    @Test
    @DisplayName("D10 : chaque mod garde sa couleur ; deux mods différents en ont deux")
    void lesCouleurs() {
        assertEquals(ForceArrows.colorOf("grue"), ForceArrows.colorOf("grue"));
        assertNotEquals(ForceArrows.colorOf("grue"), ForceArrows.colorOf("avion"));
        for (String mod : List.of("a", "grue", "avion", "x", "axion")) {
            int rgb = ForceArrows.colorOf(mod);
            assertTrue(rgb >= 0 && rgb <= 0xFFFFFF, mod);
        }
    }

    @Test
    @DisplayName("D10 : une flèche se dessine en trois segments relatifs à la caméra, la hampe d'abord")
    void lesSegments() {
        float[] segments = ForceArrows.segments(new ForceArrows.Arrow(new double[] {10, 64, 10},
                new double[] {10, 66, 10}, 0, ""), 10, 60, 10);
        assertEquals(18, segments.length);
        assertEquals(4f, segments[1]);
        assertEquals(6f, segments[4]);
        assertEquals(6f, segments[7], "chaque branche part de la pointe");
        assertTrue(segments[10] < 6f && segments[16] < 6f, "et revient en arrière");
    }
}
