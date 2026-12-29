package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-1425 : la référence CPU du shader rend les nombres du noyau.
 *
 * <p>Les attendus sont les bits que {@code move_vertex} du noyau (C-42, {@code crates/ax-deform/tests/render_parity.rs})
 * a écrits pour un lattice fixe et des cas fixes ; le rendu y ajoute son propre ordre de calcul, d'où une tolérance d'arrondi.
 */
class DeformParityTest {

    private static final int[] RES = {4, 3, 5};
    private static final float[] CENTER = {0.3f, -0.2f, 0.5f};
    private static final float[] HALF = {1.0f, 0.6f, 1.2f};
    private static final float[] ROTATION = {0.1f, 0.4f, -0.2f, 0.9f};

    /** Un cas du noyau : {@code PARITY n in <3> | <3> | w <1> | out <3> | <3> | inv <0 ou 1>}, en bits. */
    private static final String[] CASES = {
        "PARITY 0 in 3e14fb68 bc472dc0 3fb07070 | 00000000 3f800000 00000000 | w 3f800000 | out 3e13d5cf bce41298 3fb1c9d0 | bd4e10b3 3f7f9fe9 3ca3b179 | inv 0",
        "PARITY 1 in 3f454545 bf454545 3f8c0c0c | 3f19999a 00000000 3f4ccccd | w 3f800000 | out 3f477253 bf416e3b 3f8be316 | 3f1b46f8 bc970acd 3f4b79ff | inv 0",
        "PARITY 2 in 3eae36c1 3ed25ae3 bf71e0d1 | 3f800000 00000000 00000000 | w 3f19999a | out 3eb04325 3eca564d bf6d93d0 | 3f7f75b7 bcff9085 3d693be2 | inv 0",
        "PARITY 3 in bfaeeeef bd88888c 3eddddd8 | 00000000 00000000 3f800000 | w 3f800000 | out bfb490ba bdde8ca4 3ec6d39b | be301209 bba8447b 3f7c2f14 | inv 0",
        "PARITY 4 in 3ffbbbbc beaaaaaa 3f111112 | 00000000 00000000 bf800000 | w 3e800000 | out 3ffd036a bea6d3a0 3f12fc97 | 3cd5b073 3c412a1e bf7fe524 | inv 0",
        "PARITY 5 in 3ffa8fe6 bfb4df8b 4091267c | 00000000 3f800000 00000000 | w 3f800000 | out 3ffa0cd3 bfb60674 4091f349 | 3cc39c20 3f7fb977 3d22df0a | inv 0",
        "PARITY 6 in be9af045 3dbb6612 3eb25d04 | 00000000 00000000 3f800000 | w 00000000 | out be9af045 3dbb6612 3eb25d04 | 00000000 00000000 3f800000 | inv 0",
        "PARITY 7 in 3e89674a bf12a3b5 bc720340 | 00000000 3f4ccccd 3f19999a | w 3f666666 | out 3e8ee751 bf0f9924 bc9f5849 | bc14fc3f 3f4b0f9f 3f1bdfd1 | inv 0"
    };

    private static float[] floats(String text) {
        String[] words = text.trim().split("\\s+");
        float[] out = new float[words.length];
        for (int at = 0; at < words.length; at++) {
            out[at] = Float.intBitsToFloat((int) Long.parseLong(words[at], 16));
        }
        return out;
    }

    private static float[] displacement(int nodes) {
        float[] out = new float[nodes * 3];
        for (int node = 0; node < nodes; node++) {
            out[node * 3] = ((node * 37 % 23) - 11) * 0.004f;
            out[node * 3 + 1] = ((node * 53 % 29) - 14) * 0.003f;
            out[node * 3 + 2] = ((node * 17 % 19) - 9) * 0.005f;
        }
        return out;
    }

    @Test
    @DisplayName("T-1425 : la référence du shader rend, à l'arrondi près, les positions, normales et retournements du noyau")
    void sameAsKernel() {
        float[] quaternion = ROTATION.clone();
        float norm = (float) (1.0 / Math.sqrt(quaternion[0] * quaternion[0] + quaternion[1] * quaternion[1]
                + quaternion[2] * quaternion[2] + quaternion[3] * quaternion[3]));
        for (int at = 0; at < 4; at++) {
            quaternion[at] *= norm;
        }
        DeformGeometry.Region region = new DeformGeometry.Region(0, RES, CENTER, HALF, quaternion);
        DeformSurface.Lattice lattice = new DeformSurface.Lattice(RES, region.grid(RES), displacement(RES[0] * RES[1] * RES[2]),
                null, null, 1.0f);
        float[] identity = {1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0};
        for (String line : CASES) {
            String[] parts = line.split("\\|");
            float[] position = floats(parts[0].substring(parts[0].indexOf(" in ") + 4));
            float[] normal = floats(parts[1]);
            float weight = floats(parts[2].substring(parts[2].indexOf('w') + 1))[0];
            float[] expectedPosition = floats(parts[3].substring(parts[3].indexOf("out") + 3));
            float[] expectedNormal = floats(parts[4]);
            boolean expectedInverted = parts[5].trim().endsWith("1");
            DeformSurface.Moved moved = DeformSurface.move(lattice, identity, identity, position, normal, null, weight, 0, false, null);
            assertArrayEquals(expectedPosition, moved.position(), 2e-5f, "position, " + line);
            assertArrayEquals(expectedNormal, moved.normal(), 2e-4f, "normale, " + line);
            assertEquals(expectedInverted, moved.inverted(), "retournement, " + line);
        }
        assertEquals(8, CASES.length);
    }
}
