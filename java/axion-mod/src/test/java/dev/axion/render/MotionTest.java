package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Quaternionf;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-337 (ADR-204 D5) : les conventions de signe de l'attitude sur des poses connues — un nez qui monte donne un tangage
 * positif, un avant tourné vers l'ouest un lacet positif, un côté droit qui descend un roulis positif — et l'aller-retour
 * {@code Ry(lacet) · Rx(tangage) · Rz(−roulis)}.
 */
class MotionTest {

    private static float[] q(Quaternionf q) {
        return new float[] {q.x, q.y, q.z, q.w};
    }

    /** L'orientation de ces angles, dans l'ordre que D5 donne. */
    private static float[] attitude(double yaw, double pitch, double roll) {
        return q(new Quaternionf().rotateY((float) yaw).rotateX((float) pitch).rotateZ((float) -roll));
    }

    @Test
    @DisplayName("T-337 : un nez qui monte donne un tangage positif ; à plat, tout est nul")
    void leNezQuiMonte() {
        float[] plat = {0, 0, 0, 1};
        assertEquals(0.0, Motion.yaw(plat), 1e-9);
        assertEquals(0.0, Motion.pitch(plat), 1e-9);
        assertEquals(0.0, Motion.roll(plat), 1e-9);
        // Une rotation positive autour de +X lève l'avant (−Z).
        float[] cabre = q(new Quaternionf().rotateX(0.3f));
        assertEquals(0.3, Motion.pitch(cabre), 1e-6);
        assertEquals(0.0, Motion.yaw(cabre), 1e-6);
        assertEquals(0.0, Motion.roll(cabre), 1e-6);
        double[] avant = Motion.rotate(cabre, 0, 0, -1);
        assertTrue(avant[1] > 0, "l'avant monte : " + avant[1]);
    }

    @Test
    @DisplayName("T-337 : tourner vers l'ouest (−X) donne un lacet positif ; regarder le sud, π")
    void leLacetVersLOuest() {
        float[] ouest = q(new Quaternionf().rotateY(0.5f));
        assertTrue(Motion.rotate(ouest, 0, 0, -1)[0] < 0, "l'avant part vers −X");
        assertEquals(0.5, Motion.yaw(ouest), 1e-6);
        assertEquals(-0.5, Motion.yaw(q(new Quaternionf().rotateY(-0.5f))), 1e-6);
        assertEquals(Math.PI, Motion.yaw(q(new Quaternionf().rotateY((float) Math.PI))), 1e-6,
                "le sud est à π, jamais à −π");
    }

    @Test
    @DisplayName("T-337 : le côté droit (+X) qui descend donne un roulis positif")
    void leRoulisDuCoteDroit() {
        float[] penche = q(new Quaternionf().rotateZ(-0.4f));
        assertTrue(Motion.rotate(penche, 1, 0, 0)[1] < 0, "la droite descend");
        assertEquals(0.4, Motion.roll(penche), 1e-6);
        assertEquals(0.0, Motion.pitch(penche), 1e-6);
    }

    @Test
    @DisplayName("T-337 : les trois angles se relisent depuis Ry · Rx · Rz(−roulis), dans leurs intervalles")
    void lAllerRetour() {
        for (double yaw : new double[] {-3.0, -1.2, 0.0, 0.7, 2.9}) {
            for (double pitch : new double[] {-1.4, -0.6, 0.0, 0.25, 1.3}) {
                for (double roll : new double[] {-2.8, -0.9, 0.0, 0.5, 3.0}) {
                    float[] o = attitude(yaw, pitch, roll);
                    assertEquals(yaw, Motion.yaw(o), 1e-4, "lacet " + yaw + "/" + pitch + "/" + roll);
                    assertEquals(pitch, Motion.pitch(o), 1e-4, "tangage " + yaw + "/" + pitch + "/" + roll);
                    assertEquals(roll, Motion.roll(o), 1e-4, "roulis " + yaw + "/" + pitch + "/" + roll);
                }
            }
        }
    }

    @Test
    @DisplayName("T-337 : nez à la verticale, le roulis vaut 0 et le lacet prend tout")
    void laVerticale() {
        float[] vertical = attitude(0.4, Math.PI / 2, 0.3);
        assertEquals(Math.PI / 2, Motion.pitch(vertical), 1e-3);
        assertEquals(0.0, Motion.roll(vertical), 0.0);
        assertEquals(0.4 + 0.3, Motion.yaw(vertical), 1e-3, "le roulis passe au lacet");
    }

    @Test
    @DisplayName("ADR-204 D5 : une vitesse du monde se lit dans le repère du corps")
    void leRepereDuCorps() {
        float[] ouest = q(new Quaternionf().rotateY((float) (Math.PI / 2)));
        // L'avant regarde −X : une vitesse vers −X est, dans le corps, vers son avant (−Z).
        assertArrayEquals(new double[] {0, 0, -3}, Motion.toLocal(ouest, new float[] {-3, 0, 0}), 1e-6);
    }
}
