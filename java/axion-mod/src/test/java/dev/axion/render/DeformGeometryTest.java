package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.axion.definition.DefinitionIds;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1424 : les régions compilées lues par le rendu (DM-08), et leur grille de nœuds (14.2). */
class DeformGeometryTest {

    private static final float EPS = 1e-5f;

    @Test
    @DisplayName("T-1424 : les sections se lisent, les noms et les parts se retrouvent, une tuile répond à son nom")
    void parse() {
        DeformGeometry geometry = DeformTestGeometry.twoParts(List.of(
                DeformTestGeometry.region("panel", 0, 5, 0, 0, 0, 1),
                DeformTestGeometry.region("fender.t0_0_0", 1, 4, 0, 0, 0, 1),
                DeformTestGeometry.region("fender.t1_0_0", 1, 4, 2, 0, 0, 1)));
        assertNotNull(geometry);
        assertEquals(3, geometry.regionCount());
        assertEquals(List.of("panel", "fender.t0_0_0", "fender.t1_0_0"), geometry.names());
        assertArrayEquals(new int[] {0}, geometry.regionsNamed("panel"));
        assertArrayEquals(new int[] {1, 2}, geometry.regionsNamed("fender"), "les tuiles d'une région pavée");
        assertArrayEquals(new int[0], geometry.regionsNamed("fend"), "un préfixe n'est pas un nom");
        assertArrayEquals(new int[] {1, 2}, geometry.regionsOfPart(DefinitionIds.hash("hood")));
        assertArrayEquals(new int[0], geometry.regionsOfPart(DefinitionIds.hash("roof")));
    }

    @Test
    @DisplayName("T-1629 : la table des meshes découpés se lit entre les coutures et les noms ; tronquée ou démesurée, la section se refuse")
    void refinedTable() {
        List<DeformTestGeometry.Region> regions = List.of(DeformTestGeometry.region("panel", 0, 5, 0, 0, 0, 1));
        byte[] strc = DeformTestGeometry.strc(new String[] {"door"}, new int[] {0});
        byte[] node = DeformTestGeometry.nodes(List.of(DeformTestGeometry.node(-1, 0, 0, 0)));
        byte[] defm = DeformTestGeometry.defm(regions, new int[][] {{0, 3}, {2, 4}});
        DeformGeometry geometry = DeformGeometry.parse(defm, strc, node);
        assertNotNull(geometry);
        assertEquals(List.of(new DeformGeometry.Refined(0, 3), new DeformGeometry.Refined(2, 4)), geometry.refined());
        assertEquals(List.of("panel"), geometry.names(), "les noms suivent la table");
        assertNull(DeformGeometry.parse(java.util.Arrays.copyOf(defm, defm.length - 8), strc, node), "tronquée");
        for (int count : new int[] {1, 3, Integer.MAX_VALUE, -1}) {
            byte[] wrong = defm.clone();
            java.nio.ByteBuffer.wrap(wrong).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(24, count);
            assertNull(DeformGeometry.parse(wrong, strc, node), "un nombre de meshes faux : " + count);
        }
        byte[] old = defm.clone();
        old[0] = 1;
        assertNull(DeformGeometry.parse(old, strc, node), "la disposition 1 n'a pas de table");
    }

    @Test
    @DisplayName("T-1424 : une section absente, tronquée ou incohérente ne se lit pas : l'asset se dessine sans déformation")
    void refusals() {
        List<DeformTestGeometry.Region> regions = List.of(DeformTestGeometry.region("panel", 0, 5, 0, 0, 0, 1));
        byte[] strc = DeformTestGeometry.strc(new String[] {"door"}, new int[] {0});
        byte[] node = DeformTestGeometry.nodes(List.of(DeformTestGeometry.node(-1, 0, 0, 0)));
        byte[] defm = DeformTestGeometry.defm(regions);
        assertNotNull(DeformGeometry.parse(defm, strc, node));
        assertNull(DeformGeometry.parse(null, strc, node));
        assertNull(DeformGeometry.parse(defm, null, node));
        assertNull(DeformGeometry.parse(defm, strc, null));
        assertNull(DeformGeometry.parse(java.util.Arrays.copyOf(defm, defm.length - 1), strc, node), "noms tronqués");
        // Résolution 1, demi-côté nul, part inconnue, racine de part hors des nodes.
        assertNull(DeformGeometry.parse(DeformTestGeometry.defm(List.of(DeformTestGeometry.region("p", 0, 1, 0, 0, 0, 1))), strc, node));
        assertNull(DeformGeometry.parse(DeformTestGeometry.defm(List.of(DeformTestGeometry.region("p", 0, 4, 0, 0, 0, 0))), strc, node));
        assertNull(DeformGeometry.parse(DeformTestGeometry.defm(List.of(DeformTestGeometry.region("p", 3, 4, 0, 0, 0, 1))), strc, node));
        assertNull(DeformGeometry.parse(defm, DeformTestGeometry.strc(new String[] {"door"}, new int[] {5}), node));
    }

    @Test
    @DisplayName("T-1424 : la grille envoie le nœud (i, j, k) du lattice sur la cellule (i, j, k), à toute résolution de vue")
    void gridMatchesNodePositions() {
        DeformGeometry geometry = DeformTestGeometry.twoParts(
                List.of(DeformTestGeometry.region("panel", 0, 5, 1, 2, 3, 2)));
        DeformGeometry.Region region = geometry.regions().get(0);
        for (int view : new int[] {5, 3, 2}) {
            float[] grid = region.grid(new int[] {view, view, view});
            for (int k = 0; k < view; k++) {
                // La position d'un nœud : centre + (-demi + 2·demi·k/(vue-1)).
                float p = 2 + (-2.0f + 4.0f * k / (view - 1)) + (1 - 2);
                float[] at = {1 + (-2.0f + 4.0f * k / (view - 1)), 2 + (-2.0f + 4.0f * k / (view - 1)),
                    3 + (-2.0f + 4.0f * k / (view - 1))};
                for (int axis = 0; axis < 3; axis++) {
                    float g = grid[axis * 4] * at[0] + grid[axis * 4 + 1] * at[1] + grid[axis * 4 + 2] * at[2]
                            + grid[axis * 4 + 3];
                    assertEquals(k, g, EPS, "vue " + view + " axe " + axis + " nœud " + k + " (" + p + ")");
                }
            }
        }
    }

    @Test
    @DisplayName("T-1424 : une OBB tournée d'un quart de tour autour de z : le lattice la suit")
    void rotatedBox() {
        float h = (float) Math.sqrt(0.5);
        DeformTestGeometry.Region turned = new DeformTestGeometry.Region("panel", 0, new int[] {3, 3, 3},
                new float[] {0, 0, 0}, new float[] {2, 1, 1}, new float[] {0, 0, h, h});
        DeformGeometry geometry = DeformTestGeometry.twoParts(List.of(turned));
        float[] grid = geometry.regions().get(0).grid(new int[] {3, 3, 3});
        // L'axe x de la boîte, de demi-côté 2, est devenu l'axe y de la part : le point (0, 2, 0) est son nœud 2.
        float gx = grid[0] * 0 + grid[1] * 2 + grid[2] * 0 + grid[3];
        float gy = grid[4] * 0 + grid[5] * 2 + grid[6] * 0 + grid[7];
        assertEquals(2.0f, gx, EPS);
        assertEquals(1.0f, gy, EPS);
    }

    @Test
    @DisplayName("T-1424 : la part se retrouve depuis un mesh porté par un node, ou depuis l'espace de l'asset s'il est skinné (R-792)")
    void toPart() {
        DeformGeometry geometry = DeformTestGeometry.twoParts(List.of(
                DeformTestGeometry.region("panel", 0, 3, 0, 0, 0, 1)));
        // La part « door » a pour racine le node 1, à (10, 0, 0) ; un mesh du node 2, à (0, 5, 0) sous la racine du modèle.
        float[] fromNode = geometry.toPart(0, 2);
        float[] fromAsset = geometry.toPart(0, -1);
        assertNotNull(fromNode);
        assertArrayEquals(new float[] {1, 0, 0, 0, 1, 0, 0, 0, 1, -10, 0, 0}, fromAsset, EPS);
        assertArrayEquals(new float[] {1, 0, 0, 0, 1, 0, 0, 0, 1, -10, 5, 0}, fromNode, EPS);
        float[] back = DeformGeometry.inverse(fromNode);
        assertArrayEquals(new float[] {1, 0, 0, 0, 1, 0, 0, 0, 1, 10, -5, 0}, back, EPS);
    }
}
