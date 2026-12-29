package dev.axion.camera;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.definition.VehicleViews;
import dev.axion.seat.AimDirection;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CAP-122 (ADR-230 D3, D4), T-1304 : la poursuite pendant la visée, et les repères à l'écran. */
class AimViewTest {

    private static final VehicleViews.View DEHORS = new VehicleViews.View("dehors", VehicleViews.Kind.FOLLOW, -1,
            VehicleViews.ALL_SEATS, null, 9, 2.6, Double.NaN, 200, 1500, 0, 0, VehicleViews.Attitude.LEVEL);

    private static double[] vers(double lacet, double tangage) {
        AimDirection visee = new AimDirection();
        visee.set((float) lacet, (float) tangage);
        return visee.vector();
    }

    @Test
    @DisplayName("la caméra regarde la visée, à la distance de la vue, le véhicule sous le centre, qu'il ait tourné ou non")
    void poursuite() {
        ViewRig rig = new ViewRig();
        double[] vehicule = {10, 70, -4};
        for (float[] regard : new float[][] {{180, 0}, {-90, 30}, {45, -60}, {0, 89.9f}}) {
            ViewRig.Shot prise = rig.chase(DEHORS, vehicule, 8, regard[0], regard[1], (de, a) -> 1);
            assertEquals(regard[0], prise.yaw());
            assertEquals(regard[1], prise.pitch());
            double[] vu = {vehicule[0] - prise.x(), vehicule[1] + ViewRig.FOCUS_HEIGHT - prise.y(),
                vehicule[2] - prise.z()};
            assertEquals(Math.hypot(9, 2), Math.sqrt(vu[0] * vu[0] + vu[1] * vu[1] + vu[2] * vu[2]), 1e-5);
            float[] ecran = AimMarker.project(vu, prise.yaw(), prise.pitch(), 0, 70, 400, 200);
            assertEquals(200f, ecran[0], 0.01f);
            assertTrue(ecran[1] > 110f, "sous le centre : " + ecran[1]);
        }
        ViewRig.Shot mur = rig.chase(DEHORS, vehicule, 8, 180, 0, (de, a) -> 0.5);
        assertTrue(mur.z() + 4 < 5, "un bloc derrière le rapproche : " + mur);
    }

    @Test
    @DisplayName("un repère tombe au centre de ce que la caméra regarde, du bon côté, et nulle part derrière elle")
    void projection() {
        for (double[] vue : new double[][] {{180, 0}, {30, 45}, {-120, -80}}) {
            assertArrayEquals(new float[] {200, 100},
                    AimMarker.project(vers(vue[0], vue[1]), vue[0], vue[1], 25, 70, 400, 200), 0.01f);
        }
        float[] droite = AimMarker.project(vers(190, 0), 180, 0, 0, 70, 400, 200);
        assertEquals(200 + 100 * Math.tan(Math.toRadians(10)) / Math.tan(Math.toRadians(35)), droite[0], 0.01);
        assertEquals(100, droite[1], 0.01);
        assertTrue(AimMarker.project(vers(180, -10), 180, 0, 0, 70, 400, 200)[1] < 100, "plus haut, au-dessus");
        // Un tangage négatif de Minecraft regarde vers le haut ; un roulis de 90° y met la droite de travers.
        float[] roule = AimMarker.project(vers(190, 0), 180, 0, 90, 70, 400, 200);
        assertEquals(200, roule[0], 0.01);
        assertTrue(roule[1] < 100);
        assertNull(AimMarker.project(vers(0, 0), 180, 0, 0, 70, 400, 200), "derrière");
        assertNull(AimMarker.project(vers(180, 60), 180, 0, 0, 70, 400, 200), "hors de l'écran");
    }
}
