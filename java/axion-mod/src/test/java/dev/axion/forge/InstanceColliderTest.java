package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.axion.bridge.NativeBridge;
import org.junit.jupiter.api.Test;

/**
 * T-1416, côté Java (ADR-238 D6) : le balayage d'une assembly du serveur nomme cette assembly au natif, avec sa génération, et
 * passe la question telle quelle.
 */
class InstanceColliderTest {

    @Test
    void leBalayageDUneAssemblyNommeSonHandle() {
        double[] poses = new double[NativeBridge.COLLIDE_POSE];
        double[] question = {0, 1, 2, 3, 4, 5, 6, 7, 8};
        double[] reponse = new double[NativeBridge.COLLIDE_OUTPUT];
        int[] asked = new int[4];
        AxionEntities.InstanceCollider shapes =
                (index, generation, definition, mode, givenPoses, count, input, out) -> {
                    asked[0] = index;
                    asked[1] = generation;
                    asked[2] = mode;
                    asked[3] = count;
                    assertEquals(77L, definition);
                    assertSame(poses, givenPoses);
                    assertSame(question, input);
                    assertSame(reponse, out);
                    return -5;
                };
        AxionEntities.Collider collider = shapes.of(42);
        assertEquals(-5, collider.collide(77L, NativeBridge.COLLIDE_PENETRATION, poses, 1, question, reponse));
        assertArrayEquals(new int[] {42, AssemblyRuntime.GENERATION, NativeBridge.COLLIDE_PENETRATION, 1}, asked);
    }
}
