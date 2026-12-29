package dev.axion.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.IntFunction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-815, T-908, T-911 : la référence CPU de la déformation du shader (14.2, 14.6), contre ce que l'analyse donne.
 *
 * <p>Le lattice de ces essais : 3×3×3 nœuds sur la boîte {@code [-1, 1]³}, la part et le mesh dans le même repère. Le
 * nœud {@code (i, j, k)} est donc en {@code (i-1, j-1, k-1)}, et un champ linéaire est exactement celui du trilinéaire.
 */
class DeformSurfaceTest {

    private static final float EPS = 1e-5f;
    private static final float[] IDENTITY = {1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0};
    private static final int[] RES = {3, 3, 3};

    /** {@code g = p + 1} sur chaque axe. */
    private static final float[] GRID = {1, 0, 0, 1, 0, 1, 0, 1, 0, 0, 1, 1};

    private static float[] nodes(IntFunction<float[]> displacement) {
        float[] out = new float[27 * 3];
        for (int node = 0; node < 27; node++) {
            float[] d = displacement.apply(node);
            System.arraycopy(d, 0, out, node * 3, 3);
        }
        return out;
    }

    private static float[] at(int node) {
        return new float[] {node % 3 - 1, node / 3 % 3 - 1, node / 9 - 1};
    }

    private static DeformSurface.Lattice lattice(float[] plastic, float[] elastic, int[][] residuals) {
        return new DeformSurface.Lattice(RES, GRID, plastic, elastic, residuals, 0.01f);
    }

    private static DeformSurface.Lattice stretchX(float s) {
        return lattice(nodes(node -> new float[] {s * at(node)[0], 0, 0}), null, null);
    }

    private static DeformSurface.Moved move(DeformSurface.Lattice lattice, float[] p, float[] n, float[] t, float w,
            boolean keep, DeformSurface.Counters counters) {
        return DeformSurface.move(lattice, IDENTITY, IDENTITY, p, n, t, w, 0, keep, counters);
    }

    private static float[] unit(float x, float y, float z) {
        float length = (float) Math.sqrt(x * x + y * y + z * z);
        return new float[] {x / length, y / length, z / length};
    }

    @Test
    @DisplayName("T-1425 (T-815) : une translation uniforme déplace tous les sommets, ses normales et tangentes restent")
    void uniformTranslation() {
        DeformSurface.Lattice field = lattice(nodes(node -> new float[] {0.1f, -0.2f, 0.3f}), null, null);
        DeformSurface.Moved moved = move(field, new float[] {0.3f, -0.4f, 0.2f}, unit(1, 2, 2), unit(2, -1, 0), 1.0f, false, null);
        assertArrayEquals(new float[] {0.4f, -0.6f, 0.5f}, moved.position(), EPS);
        assertArrayEquals(unit(1, 2, 2), moved.normal(), EPS);
        assertArrayEquals(unit(2, -1, 0), moved.tangent(), EPS);
        assertFalse(moved.inverted());
        // Le poids def_w met à l'échelle le déplacement (14.2).
        DeformSurface.Moved half = move(field, new float[] {0.3f, -0.4f, 0.2f}, unit(1, 0, 0), null, 0.5f, false, null);
        assertArrayEquals(new float[] {0.35f, -0.5f, 0.35f}, half.position(), EPS);
        assertNull(half.tangent(), "le repli vanilla n'a pas de tangente");
    }

    @Test
    @DisplayName("T-1425 (T-815) : un étirement linéaire tourne la normale par le cofacteur, et la tangente par F")
    void stretchTurnsNormals() {
        DeformSurface.Moved moved = move(stretchX(0.2f), new float[] {0.5f, 0.1f, -0.3f}, unit(1, 1, 0), unit(1, 1, 0), 1.0f,
                false, null);
        assertEquals(0.5f * 1.2f, moved.position()[0], EPS);
        assertEquals(0.1f, moved.position()[1], EPS);
        // F = diag(1.2, 1, 1) : la normale suit F⁻ᵀ, direction (1/1.2, 1) ; la tangente F·t, direction (1.2, 1).
        assertArrayEquals(unit(1 / 1.2f, 1, 0), moved.normal(), EPS);
        assertArrayEquals(unit(1.2f, 1, 0), moved.tangent(), EPS);
        assertEquals(1.0f, length(moved.normal()), EPS);
    }

    @Test
    @DisplayName("T-1425 (T-815) : NO_DEFORM_NORMALS (R-1202) : la position bouge, la normale et la tangente restent celles de l'asset")
    void keepNormals() {
        float[] n = unit(1, 1, 0);
        DeformSurface.Moved moved = move(stretchX(0.2f), new float[] {0.5f, 0, 0}, n, n, 1.0f, true, null);
        assertEquals(0.6f, moved.position()[0], EPS);
        assertArrayEquals(n, moved.normal(), 0.0f);
        assertArrayEquals(n, moved.tangent(), 0.0f);
    }

    @Test
    @DisplayName("T-1425 (T-815) : un jacobien négatif garde la normale de repos et se compte (R-1201)")
    void invertedKeepsRestNormal() {
        DeformSurface.Counters counters = new DeformSurface.Counters();
        float[] n = unit(1, 1, 0);
        DeformSurface.Moved moved = move(stretchX(-1.5f), new float[] {0.2f, 0, 0}, n, unit(0, 1, 0), 1.0f, false, counters);
        assertTrue(moved.inverted());
        assertArrayEquals(n, moved.normal(), 0.0f);
        assertArrayEquals(unit(0, 1, 0), moved.tangent(), 0.0f);
        assertEquals(1, counters.invertedCells);
        assertEquals(1, counters.vertices);
        assertEquals(0.2f * -0.5f, moved.position()[0], EPS, "la position suit tout de même le champ");
    }

    @Test
    @DisplayName("T-1425 (T-815) : un jacobien nul — la cellule écrasée à plat — se compte retourné, la normale de repos gardée")
    void collapsedCellIsInverted() {
        DeformSurface.Counters counters = new DeformSurface.Counters();
        float[] n = unit(1, 1, 0);
        DeformSurface.Moved moved = move(stretchX(-1.0f), new float[] {0.2f, 0, 0}, n, null, 1.0f, false, counters);
        assertTrue(moved.inverted(), "F = diag(0, 1, 1) : déterminant nul");
        assertArrayEquals(n, moved.normal(), 0.0f);
        assertEquals(1, counters.invertedCells);
    }

    /** {@code d = (0,2·y, 0,3·z, 0,1·x)} : F = I + cisaillement, sans symétrie entre ses colonnes. */
    private static DeformSurface.Lattice shear() {
        return lattice(nodes(node -> {
            float[] p = at(node);
            return new float[] {0.2f * p[1], 0.3f * p[2], 0.1f * p[0]};
        }), null, null);
    }

    private static double[][] shearGradient(double w) {
        return new double[][] {{1, 0.2 * w, 0}, {0, 1, 0.3 * w}, {0.1 * w, 0, 1}};
    }

    private static double[] times(double[][] f, double[] v) {
        return new double[] {f[0][0] * v[0] + f[0][1] * v[1] + f[0][2] * v[2], f[1][0] * v[0] + f[1][1] * v[1] + f[1][2] * v[2],
            f[2][0] * v[0] + f[2][1] * v[1] + f[2][2] * v[2]};
    }

    /** {@code F⁻ᵀ·v} par la matrice adjointe, normalisé : la direction du cofacteur. */
    private static double[] inverseTransposeDirection(double[][] f, double[] v) {
        double[][] cof = new double[3][3];
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                int i1 = (i + 1) % 3;
                int i2 = (i + 2) % 3;
                int j1 = (j + 1) % 3;
                int j2 = (j + 2) % 3;
                cof[i][j] = f[i1][j1] * f[i2][j2] - f[i1][j2] * f[i2][j1];
            }
        }
        double[] out = times(cof, v);
        double length = Math.sqrt(out[0] * out[0] + out[1] * out[1] + out[2] * out[2]);
        return new double[] {out[0] / length, out[1] / length, out[2] / length};
    }

    @Test
    @DisplayName("T-1425 (T-815) : un cisaillement, au poids plein et au demi-poids : normale par le cofacteur, tangente par F, toutes composantes")
    void shearTurnsNormalAndTangent() {
        for (double w : new double[] {1.0, 0.5}) {
            float[] n = unit(1, 2, 2);
            float[] t = {0.3f, 0.4f, 0.5f};
            DeformSurface.Moved moved = move(shear(), new float[] {0.1f, -0.2f, 0.4f}, n, t, (float) w, false, null);
            double[][] f = shearGradient(w);
            double[] expectedNormal = inverseTransposeDirection(f, new double[] {n[0], n[1], n[2]});
            double[] pushed = times(f, new double[] {t[0], t[1], t[2]});
            double length = Math.sqrt(pushed[0] * pushed[0] + pushed[1] * pushed[1] + pushed[2] * pushed[2]);
            for (int c = 0; c < 3; c++) {
                assertEquals(expectedNormal[c], moved.normal()[c], 1e-5, "normale " + c + " au poids " + w);
                assertEquals(pushed[c] / length, moved.tangent()[c], 1e-5, "tangente " + c + " au poids " + w);
            }
            // La position : le déplacement du champ linéaire, mis au poids.
            assertEquals(0.1f + w * 0.2f * -0.2f, moved.position()[0], 1e-5);
            assertEquals(-0.2f + w * 0.3f * 0.4f, moved.position()[1], 1e-5);
            assertEquals(0.4f + w * 0.1f * 0.1f, moved.position()[2], 1e-5);
        }
    }

    @Test
    @DisplayName("T-1425 (T-815) : hors de la boîte, le sommet prend le nœud du bord, jamais une extrapolation")
    void clampedOutsideBox() {
        DeformSurface.Lattice field = stretchX(0.2f);
        DeformSurface.Moved far = move(field, new float[] {5.0f, 0, 0}, unit(1, 0, 0), null, 1.0f, false, null);
        // Le bord x = +1 déplace de 0.2 ; au-delà, le déplacement ne croît pas.
        assertEquals(5.2f, far.position()[0], EPS);
        DeformSurface.Moved below = move(field, new float[] {-9.0f, 0, 0}, unit(1, 0, 0), null, 1.0f, false, null);
        assertEquals(-9.2f, below.position()[0], EPS);
    }

    @Test
    @DisplayName("T-1425 (T-815) : l'élastique s'ajoute au plastique, nœud par nœud")
    void elasticAdds() {
        DeformSurface.Lattice field = lattice(nodes(node -> new float[] {0.1f, 0, 0}), nodes(node -> new float[] {0, 0.05f, 0}), null);
        DeformSurface.Moved moved = move(field, new float[] {0, 0, 0}, unit(0, 1, 0), null, 1.0f, false, null);
        assertArrayEquals(new float[] {0.1f, 0.05f, 0}, moved.position(), EPS);
    }

    @Test
    @DisplayName("T-1425 (T-911) : huit lectures de nœud par sommet pour le plastique, huit de plus pour l'élastique, partagées avec le gradient")
    void eightFetchesPerLayer() {
        DeformSurface.Counters counters = new DeformSurface.Counters();
        move(stretchX(0.1f), new float[] {0.2f, 0.3f, 0.4f}, unit(0, 0, 1), unit(1, 0, 0), 1.0f, false, counters);
        assertEquals(8, counters.plasticFetches, "le déplacement et le gradient lisent les mêmes huit nœuds");
        assertEquals(8, counters.fetches());
        assertEquals(0, counters.elasticFetches);
        assertEquals(0, counters.residualFetches);

        DeformSurface.Counters both = new DeformSurface.Counters();
        DeformSurface.Lattice field = lattice(nodes(node -> new float[] {0.1f, 0, 0}), nodes(node -> new float[] {0, 0.1f, 0}), null);
        move(field, new float[] {0.2f, 0.3f, 0.4f}, unit(0, 0, 1), null, 1.0f, false, both);
        assertEquals(8, both.plasticFetches);
        assertEquals(8, both.elasticFetches);
        assertEquals(16, both.fetches());
        // Un normale ou non, la même charge : les lectures ne dépendent pas du calcul du gradient.
        DeformSurface.Counters kept = new DeformSurface.Counters();
        move(field, new float[] {0.2f, 0.3f, 0.4f}, unit(0, 0, 1), null, 1.0f, true, kept);
        assertEquals(16, kept.fetches());
    }

    @Test
    @DisplayName("T-1425 (T-911) : la recherche d'un résidu coûte au plus ⌈log₂(n+1)⌉ lectures, et rien hors de la table")
    void residualSearch() {
        int[][] entries = new int[7][];
        for (int rank = 0; rank < 7; rank++) {
            entries[rank] = new int[] {10 + rank * 10, rank + 1, -(rank + 1), 2};
        }
        DeformSurface.Lattice field = lattice(nodes(node -> new float[3]), null, entries);
        for (int rank = 0; rank < 7; rank++) {
            DeformSurface.Counters counters = new DeformSurface.Counters();
            DeformSurface.Moved moved = DeformSurface.move(field, IDENTITY, IDENTITY, new float[] {0, 0, 0}, unit(0, 1, 0),
                    null, 1.0f, 10 + rank * 10, false, counters);
            assertArrayEquals(new float[] {(rank + 1) * 0.01f, -(rank + 1) * 0.01f, 0.02f}, moved.position(), EPS);
            assertTrue(counters.residualFetches >= 1 && counters.residualFetches <= 3, "sommet " + rank);
            assertEquals(8 + counters.residualFetches, counters.fetches());
        }
        DeformSurface.Counters miss = new DeformSurface.Counters();
        DeformSurface.Moved none = DeformSurface.move(field, IDENTITY, IDENTITY, new float[] {0, 0, 0}, unit(0, 1, 0), null,
                1.0f, 55, false, miss);
        assertArrayEquals(new float[] {0, 0, 0}, none.position(), 0.0f);
        assertTrue(miss.residualFetches <= 3);
    }

    @Test
    @DisplayName("T-1425 (T-908) : le skinning vient avant la déformation : le champ se lit à la position skinnée, pas à celle du repos")
    void deformationFollowsSkinning() {
        // Seule la face x = +1 du lattice se déplace, de 0.3 sur y.
        DeformSurface.Lattice field = lattice(nodes(node -> new float[] {0, at(node)[0] > 0.5f ? 0.3f : 0, 0}), null, null);
        float[] rest = {-1.0f, 0, 0};
        // La palette a translaté le sommet de 2 sur x : il est maintenant sur la face déformée.
        float[] skinned = {1.0f, 0, 0};
        DeformSurface.Moved atRest = move(field, rest, unit(0, 1, 0), null, 1.0f, false, null);
        DeformSurface.Moved afterSkin = move(field, skinned, unit(0, 1, 0), null, 1.0f, false, null);
        assertEquals(0.0f, atRest.position()[1], EPS);
        assertEquals(0.3f, afterSkin.position()[1], EPS);
    }

    @Test
    @DisplayName("T-1425 (T-815) : un mesh décalé de sa part se lit par sa matrice, et le déplacement revient à son repère")
    void partSpace() {
        // Le mesh est à +10 sur x dans l'espace de l'asset ; sa part à l'origine : toPart retranche 10.
        float[] toPart = {1, 0, 0, 0, 1, 0, 0, 0, 1, -10, 0, 0};
        float[] fromPart = {1, 0, 0, 0, 1, 0, 0, 0, 1, 10, 0, 0};
        DeformSurface.Moved moved = DeformSurface.move(stretchX(0.2f), toPart, fromPart, new float[] {10.5f, 0, 0},
                unit(1, 0, 0), null, 1.0f, 0, false, null);
        assertEquals(10.6f, moved.position()[0], EPS);
        // Une part tournée d'un quart de tour (x de la part vers y du mesh) : le déplacement du champ, sur x de la part,
        // revient par l'inverse, sur -y du mesh.
        float[] quarter = {0, 1, 0, -1, 0, 0, 0, 0, 1, 0, 0, 0};
        float[] back = {0, -1, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0};
        DeformSurface.Lattice shift = lattice(nodes(node -> new float[] {0.1f, 0, 0}), null, null);
        DeformSurface.Moved turned = DeformSurface.move(shift, quarter, back, new float[] {0, 0, 0}, unit(1, 0, 0), null, 1.0f,
                0, false, null);
        assertArrayEquals(new float[] {0.0f, -0.1f, 0.0f}, turned.position(), EPS);
    }

    private static float length(float[] v) {
        return (float) Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
    }
}
