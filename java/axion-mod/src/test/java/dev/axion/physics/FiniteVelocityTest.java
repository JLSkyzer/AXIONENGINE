package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-211 D10 : une vitesse imposée se juge après sa conversion en {@code float}, celle que le natif reçoit. */
class FiniteVelocityTest {

    @Test
    @DisplayName("ADR-211 D10 : 1e300 m/s, fini en double, est infini en float : refusé")
    void finieEnFloat() {
        assertArrayEquals(new float[] {1f, -2.5f, 1e30f}, FiniteVelocity.floats(1, -2.5, 1e30, "essai"));
        assertThrows(IllegalArgumentException.class, () -> FiniteVelocity.floats(1e300, 0, 0, "essai"));
        assertThrows(IllegalArgumentException.class, () -> FiniteVelocity.floats(0, -1e39, 0, "essai"));
        assertThrows(IllegalArgumentException.class, () -> FiniteVelocity.floats(0, 0, Double.NaN, "essai"));
    }
}
