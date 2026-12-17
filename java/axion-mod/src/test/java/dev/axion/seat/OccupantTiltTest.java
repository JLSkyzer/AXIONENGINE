package dev.axion.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-209 D3, T-458 : le dessin d'un occupant penche avec son siège, sans rien changer sur un siège droit. */
class OccupantTiltTest {

    /** {@return la rotation d'angle {@code degrees} autour de l'axe unitaire donné} */
    private static float[] around(double ax, double ay, double az, double degrees) {
        double half = Math.toRadians(degrees) / 2;
        double s = Math.sin(half);
        return new float[] {(float) (ax * s), (float) (ay * s), (float) (az * s), (float) Math.cos(half)};
    }

    /** Un siège tourné de son lacet de Minecraft, puis cabré (nez en haut) et penché à droite, dans son repère. */
    private static float[] seat(double yaw, double pitch, double roll) {
        float[] heading = around(0, 1, 0, 180 - yaw);
        float[] raised = around(1, 0, 0, pitch);
        float[] banked = around(0, 0, 1, -roll);
        return SeatPlacement.multiply(SeatPlacement.multiply(heading, raised), banked);
    }

    /** Le lacet de Minecraft d'un corps : {@code Ry(180° − corps)}. */
    private static float[] body(double yaw) {
        return around(0, 1, 0, 180 - yaw);
    }

    private static void sameVector(float[] expected, float[] actual, double tolerance, String what) {
        for (int i = 0; i < 3; i++) {
            assertEquals(expected[i], actual[i], tolerance, what + " [" + i + "]");
        }
    }

    /** Les deux rotations tournent l'avant, le haut et la droite à l'identique. */
    private static void sameRotation(float[] expected, float[] actual, double tolerance, String what) {
        for (float[] axis : new float[][] {{0, 0, -1}, {0, 1, 0}, {1, 0, 0}}) {
            sameVector(SeatPlacement.rotate(expected, axis), SeatPlacement.rotate(actual, axis), tolerance, what);
        }
    }

    private static double angle(float[] a, float[] b) {
        double dot = Math.abs(a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]);
        return Math.toDegrees(2 * Math.acos(Math.min(1, dot)));
    }

    @Test
    @DisplayName("T-458 : sur un siège droit, quel que soit son lacet, l'inclinaison est l'identité")
    void droit() {
        for (double yaw = -180; yaw < 180; yaw += 7.5) {
            float[] tilt = OccupantTilt.of(seat(yaw, 0, 0));
            assertTrue(OccupantTilt.level(tilt), "lacet " + yaw);
        }
        assertFalse(OccupantTilt.level(OccupantTilt.of(seat(30, 0, 5))), "un roulis de 5° penche");
    }

    @Test
    @DisplayName("T-458 : un roulis pur penche le dessin autour de l'avant du siège, du roulis du siège")
    void roulisPur() {
        float[] tilt = OccupantTilt.of(seat(0, 0, 25));
        // Le siège regarde vers le sud (+Z) : l'inclinaison tourne de 25° autour de son avant, haut vers sa droite.
        sameRotation(around(0, 0, 1, 25), tilt, 1e-5, "roulis");
        float[] up = SeatPlacement.rotate(tilt, new float[] {0, 1, 0});
        // La droite du siège tourné vers le sud est −X : le haut y penche.
        assertTrue(up[0] < -0.4f, "le haut penche à droite du siège");
    }

    @Test
    @DisplayName("T-458 : le dessin, son lacet de corps compris, est le siège tourné de l'écart du corps, au-delà de la verticale")
    void corpsDansLeSiege() {
        double[][] attitudes = {
            {0, 0, 0}, {40, 8, 25}, {-120, 30, -60}, {75, 89.9, 10}, {75, 90, 0}, {10, 120, 0}, {200, 180, 0},
            {-35, 250, 15}, {15, -90, 0}, {60, 0, 180}, {0, 45, 135}
        };
        for (double[] a : attitudes) {
            float[] seat = seat(a[0], a[1], a[2]);
            float seatYaw = SeatPlacement.yaw(seat);
            for (double gap : new double[] {0, 30, -50, 179}) {
                float[] drawn = SeatPlacement.multiply(OccupantTilt.of(seat), body(seatYaw + gap));
                float[] expected = SeatPlacement.multiply(seat, around(0, 1, 0, -gap));
                sameRotation(expected, drawn, 2e-4, "attitude " + a[0] + "/" + a[1] + "/" + a[2] + ", écart " + gap);
            }
            sameVector(SeatPlacement.rotate(seat, new float[] {0, 1, 0}),
                    SeatPlacement.rotate(OccupantTilt.of(seat), new float[] {0, 1, 0}), 2e-4, "le haut du siège");
        }
    }

    @Test
    @DisplayName("T-458, ADR-209 tranche 5 : assis, le dessin est le siège, quel que soit le lacet du corps ; l'identité"
            + " sur un siège droit, le corps à son lacet")
    void assisFaceAuSiege() {
        double[][] attitudes = {{0, 0, 0}, {40, 8, 25}, {-120, 30, -60}, {75, 90, 0}, {200, 180, 0}, {60, 0, 180}};
        for (double[] a : attitudes) {
            float[] seat = seat(a[0], a[1], a[2]);
            float seatYaw = SeatPlacement.yaw(seat);
            for (double gap : new double[] {0, 30, -50, 90, 165, 179}) {
                float[] drawn = SeatPlacement.multiply(OccupantTilt.seated(seat, (float) (seatYaw + gap)),
                        body(seatYaw + gap));
                sameRotation(seat, drawn, 2e-4, "attitude " + a[0] + "/" + a[1] + "/" + a[2] + ", écart " + gap);
            }
        }
        for (double yaw = -180; yaw < 180; yaw += 7.5) {
            assertTrue(OccupantTilt.level(OccupantTilt.seated(seat(yaw, 0, 0), (float) yaw)), "lacet " + yaw);
        }
        assertFalse(OccupantTilt.level(OccupantTilt.seated(seat(0, 0, 0), 90f)), "un corps de travers se tourne");
    }

    @Test
    @DisplayName("T-458 : tourné du lacet du siège d'image en image, le corps reste assis tout au long d'une boucle et d'un tonneau")
    void boucleEtTonneau() {
        for (boolean loop : new boolean[] {true, false}) {
            float[] first = seat(30, 8, 25);
            float body = SeatPlacement.yaw(first) + 20;
            float last = SeatPlacement.yaw(first);
            float[] before = null;
            for (double t = 0; t <= 360; t += 0.25) {
                float[] seat = loop ? seat(30, 8 + t, 25) : seat(30, 8, 25 + t);
                float yaw = SeatPlacement.yaw(seat);
                // Comme SeatedPassengers : le corps tourne de ce que le lacet du siège a tourné.
                float delta = yaw - last;
                delta -= 360f * (float) Math.floor((delta + 180f) / 360f);
                body += delta;
                last = yaw;
                float[] drawn = SeatPlacement.multiply(OccupantTilt.of(seat), body(body));
                sameRotation(SeatPlacement.multiply(seat, around(0, 1, 0, -20)), drawn, 5e-3,
                        (loop ? "boucle " : "tonneau ") + t);
                if (before != null) {
                    assertTrue(angle(before, drawn) < 1.0, (loop ? "boucle" : "tonneau") + " : saut à " + t);
                }
                before = drawn;
            }
        }
    }
}
