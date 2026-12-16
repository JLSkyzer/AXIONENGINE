package dev.axion.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.bridge.SimClusters;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-207 D6 : la géométrie de l'overlay {@code clusters}. */
class ClusterZonesTest {

    private static final SimClusters.Cluster CLUSTER = new SimClusters.Cluster(1, 3, 1200, 64, -80, 300);

    /** Chaque arête : une seule coordonnée varie, de la longueur du côté ; douze arêtes distinctes. */
    private static void assertBox(float[] segments, double half, double centerX, double centerY, double centerZ) {
        assertEquals(12 * DebugGeometry.FLOATS_PER_SEGMENT, segments.length, "douze arêtes");
        Set<String> seen = new HashSet<>();
        for (int at = 0; at < segments.length; at += DebugGeometry.FLOATS_PER_SEGMENT) {
            int varying = 0;
            for (int axis = 0; axis < 3; axis++) {
                float a = segments[at + axis];
                float b = segments[at + 3 + axis];
                double center = axis == 0 ? centerX : axis == 1 ? centerY : centerZ;
                if (a != b) {
                    varying++;
                    assertEquals(2 * half, Math.abs(b - a), 1e-3, "l'arête a la longueur du côté");
                } else {
                    assertEquals(half, Math.abs(a - center), 1e-3, "une arête reste sur une face");
                }
            }
            assertEquals(1, varying, "une seule coordonnée varie le long d'une arête");
            seen.add(java.util.Arrays.toString(java.util.Arrays.copyOfRange(segments, at, at + 6)));
        }
        assertEquals(12, seen.size(), "douze arêtes distinctes");
    }

    @Test
    @DisplayName("La zone est le cube de 1 024 blocs de demi-côté autour de l'origine, relatif à la caméra")
    void zone() {
        assertBox(ClusterZones.zone(CLUSTER, 1200, 64, -80), 1024, 0, 0, 0);
        // Une caméra décalée : le centre se déplace de l'inverse, les arêtes gardent leur longueur.
        assertBox(ClusterZones.zone(CLUSTER, 1210, 60, -100), 1024, -10, 4, 20);
    }

    @Test
    @DisplayName("L'étendue est le cube de la plus grande distance d'un corps ; une grappe sans corps n'en a pas")
    void etendue() {
        assertBox(ClusterZones.reach(CLUSTER, 1200, 64, -80), 300, 0, 0, 0);
        assertEquals(0, ClusterZones.reach(new SimClusters.Cluster(0, 0, 0, 0, 0, 0), 0, 0, 0).length);
        assertEquals(0, ClusterZones.reach(new SimClusters.Cluster(0, 2, 0, 0, 0, 0), 0, 0, 0).length,
                "des corps tous à l'origine : rien à encadrer");
    }

    @Test
    @DisplayName("Les axes partent de l'origine, de 8 blocs, x puis y puis z")
    void axes() {
        float[] axes = ClusterZones.axes(CLUSTER, 1190, 64, -80);
        assertEquals(3 * DebugGeometry.FLOATS_PER_SEGMENT, axes.length);
        assertTrue(java.util.Arrays.equals(new float[] {10, 0, 0, 18, 0, 0}, java.util.Arrays.copyOfRange(axes, 0, 6)));
        assertTrue(java.util.Arrays.equals(new float[] {10, 0, 0, 10, 8, 0}, java.util.Arrays.copyOfRange(axes, 6, 12)));
        assertTrue(java.util.Arrays.equals(new float[] {10, 0, 0, 10, 0, 8}, java.util.Arrays.copyOfRange(axes, 12, 18)));
    }
}
