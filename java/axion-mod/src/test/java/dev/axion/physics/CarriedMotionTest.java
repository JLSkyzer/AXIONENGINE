package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-178 D6, R-717, CAP-14 : la place et la vitesse du point où une entité portée est posée. */
class CarriedMotionTest {

    private static final double PRES = 1e-6;

    @Test
    @DisplayName("Entre deux poses d'un tick, le point est sur la plus récente et va à la vitesse de son corps")
    void translation() {
        double[] avant = {0.0, 1.0, 0.0, 0, 0, 0, 1};
        double[] apres = {0.4, 1.2, -0.1, 0, 0, 0, 1};
        assertArrayEquals(new double[] {1.4, 2.2, -0.1, 8.0, 4.0, -2.0},
                CarriedMotion.between(apres, avant, 0, new double[] {1.0, 1.0, 0.0}), PRES);
    }

    @Test
    @DisplayName("Un corps qui tourne sur place emmène un point loin de son origine")
    void rotation() {
        double demi = Math.sqrt(0.5);
        // D'aucune rotation à un quart de tour autour de la verticale : le point à un mètre sur +X passe sur -Z.
        double[] avant = {10.0, 5.0, 10.0, 0, 0, 0, 1};
        double[] apres = {10.0, 5.0, 10.0, 0, demi, 0, demi};
        assertArrayEquals(new double[] {10.0, 5.0, 9.0, -20.0, 0.0, -20.0},
                CarriedMotion.between(apres, avant, 0, new double[] {1.0, 0.0, 0.0}), PRES);
    }

    @Test
    @DisplayName("Le rang du corps choisit ses deux poses")
    void rang() {
        double[] avant = {0, 0, 0, 0, 0, 0, 1, 3.0, 0.0, 0.0, 0, 0, 0, 1};
        double[] apres = {9, 9, 9, 0, 0, 0, 1, 3.1, 0.0, 0.0, 0, 0, 0, 1};
        assertArrayEquals(new double[] {3.1, 0.0, 0.0, 2.0, 0.0, 0.0},
                CarriedMotion.between(apres, avant, 1, new double[] {0.0, 0.0, 0.0}), PRES);
    }
}
