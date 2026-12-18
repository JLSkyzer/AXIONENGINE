package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.asset.Anatomy;
import dev.axion.definition.MovingSurfaces;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-969 (R-639, ADR-216 D7) : ce qu'une surface mobile ajoute au portage — la surface du collider touché, la vitesse au monde
 * depuis la pose du corps et celle du node, les faces admises, le pas d'un tick, l'horizontale qu'un saut garde.
 */
class SurfaceCarryTest {

    private static final double EPS = 1.0e-9;

    /** Un quart de tour autour de +Y : {@code (0, sin 45°, 0, cos 45°)}. */
    private static final float[] QUART_Y = {0f, (float) Math.sin(Math.PI / 4), 0f, (float) Math.cos(Math.PI / 4)};

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    /**
     * Trois nodes sur un corps : {@code chassis} (0, racine), {@code bande} (1, son enfant, tourné d'un quart de tour autour
     * de +Y ou non), {@code rebord} (2, autre racine). Le collider 0 est porté par {@code rebord}, le 1 par {@code bande}.
     */
    private static Anatomy anatomie(float[] rotationBande) {
        float[] poses = new float[21];
        poses[6] = 1f;
        System.arraycopy(new float[] {0f, 0.5f, 0f}, 0, poses, 7, 3);
        System.arraycopy(rotationBande, 0, poses, 10, 4);
        poses[20] = 1f;
        return Anatomy.of(new int[] {-1, 0, -1}, new int[] {0, 0, 0}, poses, new int[][] {{2, 1}});
    }

    private static MovingSurfaces.Surface surface(String node, float... velocity) {
        return new MovingSurfaces.Surface("s_" + node, node, velocity, 0.79, null);
    }

    /** La pose d'un corps à l'origine, de rotation {@code q}. */
    private static double[] pose(double x, double y, double z, double w) {
        return new double[] {0.0, 0.0, 0.0, x, y, z, w};
    }

    private static final double[] DROIT = pose(0.0, 0.0, 0.0, 1.0);

    private static final double[] HAUT = {0.0, 1.0, 0.0};

    @Test
    @DisplayName("T-969 : la surface d'un collider — son node ou un ancêtre, sur le corps ; la dernière en marche l'emporte,"
            + " comme l'index natif ; sans elle, la dernière qui le couvre")
    void surfaceDuCollider() {
        Anatomy anatomie = anatomie(IDENTITE);
        // s0 sur la bande, s1 sur le châssis (son ancêtre).
        int[] nodes = {1, 0};
        assertEquals(1, SurfaceCarry.surfaceOf(anatomie, 0, 1, nodes, new float[] {1f, 1f}));
        assertEquals(0, SurfaceCarry.surfaceOf(anatomie, 0, 1, nodes, new float[] {1f, 0f}));
        assertEquals(1, SurfaceCarry.surfaceOf(anatomie, 0, 1, nodes, new float[] {0f, 0f}), "arrêtées : la dernière");
        assertEquals(-1, SurfaceCarry.surfaceOf(anatomie, 0, 0, nodes, new float[] {1f, 1f}), "le rebord n'en porte pas");
        assertEquals(-1, SurfaceCarry.surfaceOf(anatomie, 1, 0, nodes, new float[] {1f, 1f}), "corps hors de la table");
        assertEquals(-1, SurfaceCarry.surfaceOf(anatomie, 0, 1, new int[] {-1}, new float[] {1f}), "node non résolu");
        assertArrayEquals(new int[] {1, -1}, SurfaceCarry.nodes(
                List.of(surface("bande", 0f, 0f, -2f), surface("absent", 1f, 0f, 0f)), List.of("chassis", "bande", "rebord")));
    }

    @Test
    @DisplayName("T-969 : la vitesse au monde se tourne par le node dans le corps puis par le corps, commande appliquée")
    void vitesseAuMonde() {
        float[] v = {0f, 0f, -2f};
        assertArrayEquals(new double[] {0.0, 0.0, -2.0}, SurfaceCarry.faceVelocity(DROIT, 0, IDENTITE, v, 0.79, 1.0, HAUT),
                1e-6);
        assertArrayEquals(new double[] {0.0, 0.0, 1.0}, SurfaceCarry.faceVelocity(DROIT, 0, IDENTITE, v, 0.79, -0.5, HAUT),
                1e-6, "à contresens, à moitié");
        // Le node tourné d'un quart de tour autour de +Y : son −Z est le −X du corps.
        assertArrayEquals(new double[] {-2.0, 0.0, 0.0}, SurfaceCarry.faceVelocity(DROIT, 0, QUART_Y, v, 0.79, 1.0, HAUT),
                1e-6);
        // Le corps tourné de même, au second rang des poses : un demi-tour en tout.
        double[] deux = new double[14];
        System.arraycopy(DROIT, 0, deux, 0, 7);
        System.arraycopy(pose(QUART_Y[0], QUART_Y[1], QUART_Y[2], QUART_Y[3]), 0, deux, 7, 7);
        assertArrayEquals(new double[] {0.0, 0.0, 2.0}, SurfaceCarry.faceVelocity(deux, 1, QUART_Y, v, 0.79, 1.0, HAUT),
                1e-6);
        // Un corps penché de 20° autour de X : la bande penche avec lui, sa face aussi ; la vitesse reste dans la face.
        double demi = Math.toRadians(20.0) / 2.0;
        double[] penche = pose(Math.sin(demi), 0.0, 0.0, Math.cos(demi));
        double[] normale = {0.0, Math.cos(2 * demi), Math.sin(2 * demi)};
        double[] w = SurfaceCarry.faceVelocity(penche, 0, IDENTITE, v, 0.79, 1.0, normale);
        assertArrayEquals(new double[] {0.0, 2.0 * Math.sin(2 * demi), -2.0 * Math.cos(2 * demi)}, w, 1e-6);
    }

    @Test
    @DisplayName("T-969 : faces admises par max_angle — le dessus oui, le flanc et le dessous non ; la vitesse se projette sur"
            + " la face")
    void facesAdmises() {
        float[] v = {0f, 0f, -2f};
        assertNull(SurfaceCarry.faceVelocity(DROIT, 0, IDENTITE, v, 0.79, 1.0, new double[] {1.0, 0.0, 0.0}), "flanc");
        assertNull(SurfaceCarry.faceVelocity(DROIT, 0, IDENTITE, v, 0.79, 1.0, new double[] {0.0, 0.0, 1.0}), "bout");
        assertNull(SurfaceCarry.faceVelocity(DROIT, 0, IDENTITE, v, 0.79, 1.0, new double[] {0.0, -1.0, 0.0}), "dessous");
        double[] limite = {0.0, Math.cos(0.85), Math.sin(0.85)};
        assertNull(SurfaceCarry.faceVelocity(DROIT, 0, IDENTITE, v, 0.79, 1.0, limite), "au-delà de max_angle");
        double[] dedans = {0.0, Math.cos(0.7), Math.sin(0.7)};
        double[] w = SurfaceCarry.faceVelocity(DROIT, 0, IDENTITE, v, 0.79, 1.0, dedans);
        assertTrue(w != null, "en deçà de max_angle");
        double along = -2.0 * dedans[2];
        assertArrayEquals(new double[] {0.0, -along * dedans[1], -2.0 - along * dedans[2]}, w, 1e-9);
        assertEquals(0.0, w[0] * dedans[0] + w[1] * dedans[1] + w[2] * dedans[2], EPS, "dans le plan de la face");
    }

    @Test
    @DisplayName("T-969 : le terme ajouté au portage — vitesse × 1/20 s, ou rien et pourquoi")
    void termeAjoute() {
        Anatomy anatomie = anatomie(IDENTITE);
        List<MovingSurfaces.Surface> surfaces = List.of(surface("bande", 0f, 0f, -2f));
        int[] nodes = {1};
        SurfaceCarry.Drive marche = SurfaceCarry.resolve(surfaces, nodes, new float[] {1f}, anatomie, DROIT, 0, 1, HAUT);
        assertTrue(marche.driven());
        assertEquals(0, marche.surface());
        assertArrayEquals(new double[] {0.0, 0.0, -0.1}, marche.perTick(), EPS);

        SurfaceCarry.Drive arretee = SurfaceCarry.resolve(surfaces, nodes, new float[] {0f}, anatomie, DROIT, 0, 1, HAUT);
        assertEquals(SurfaceCarry.Reason.STOPPED, arretee.reason());
        assertArrayEquals(new double[3], arretee.perTick(), EPS);

        SurfaceCarry.Drive flanc = SurfaceCarry.resolve(surfaces, nodes, new float[] {1f}, anatomie, DROIT, 0, 1,
                new double[] {1.0, 0.0, 0.0});
        assertEquals(SurfaceCarry.Reason.FACE, flanc.reason());
        assertArrayEquals(new double[3], flanc.velocity(), EPS);

        assertSame(SurfaceCarry.Drive.NONE,
                SurfaceCarry.resolve(surfaces, nodes, new float[] {1f}, anatomie, DROIT, 0, 0, HAUT), "le rebord");
        assertSame(SurfaceCarry.Drive.NONE,
                SurfaceCarry.resolve(List.of(), new int[0], new float[0], anatomie, DROIT, 0, 1, HAUT), "sans surface");
        assertSame(SurfaceCarry.Drive.NONE,
                SurfaceCarry.resolve(surfaces, nodes, new float[] {1f}, anatomie, DROIT, 0, -1, HAUT), "collider inconnu");
        assertSame(SurfaceCarry.Drive.NONE,
                SurfaceCarry.resolve(surfaces, nodes, new float[] {1f}, anatomie, DROIT, 0, 1, null), "normale inconnue");
        assertSame(SurfaceCarry.Drive.NONE,
                SurfaceCarry.resolve(surfaces, nodes, new float[] {1f}, anatomie, DROIT, 1, 1, HAUT), "pose absente");

        SurfaceCarry.Drive coupee = marche.withheld(SurfaceCarry.Reason.GOVERNOR);
        assertFalse(coupee.driven());
        assertEquals(0, coupee.surface());
        assertArrayEquals(new double[3], coupee.perTick(), EPS, "le palier du gouverneur : rien d'ajouté");
        assertTrue(marche.driven(), "l'original ne change pas");
    }

    @Test
    @DisplayName("T-969 : un joueur qui saute garde l'horizontale du portage, corps et surface, pas sa verticale")
    void sautGardeLHorizontale() {
        assertArrayEquals(new double[] {0.1, 0.0, -0.2}, SurfaceCarry.jumpKeeps(new double[] {0.1, 0.05, -0.2}), EPS);
    }
}
