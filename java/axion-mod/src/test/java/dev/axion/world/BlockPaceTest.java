package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.world.WorldTilePlanner.SectionKey;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1646 : sous une échelle des distances, un engin se regarde en blocs, pas en mètres (A420, ADR-207 D5, R-646 à R-649). */
class BlockPaceTest {

    /** La section (4, 0, 0) n'est pas prête : de x = 64 à 80. */
    private static final TerrainGuard.Probe MUR = (x, y, z) -> x == 4 && y == 0 && z == 0;

    private static double[] boite(double avant) {
        return new double[] {avant - 2, 4, 4, avant, 6, 6};
    }

    private static SectionKey garde(double avant, double[] allure) {
        return TerrainGuard.blocking(0L, boite(avant), allure[0], allure[1], allure[2], MUR);
    }

    @Test
    @DisplayName("Sans échelle, l'allure est la vitesse, au bit près")
    void sansEchelle() {
        assertArrayEquals(new double[] {12.3, -4.5, 6.7}, BlockPace.of(12.3, -4.5, 6.7, 1, true));
        assertArrayEquals(new double[] {12.3, -4.5, 6.7}, BlockPace.of(12.3, -4.5, 6.7, 0.5, true));
        assertArrayEquals(new double[] {12.3, -4.5, 6.7}, BlockPace.of(12.3, -4.5, 6.7, Double.NaN, true));
    }

    @Test
    @DisplayName("Le plan horizontal se divise ; la verticale, seulement quand l'échelle porte sur les trois axes")
    void axes() {
        assertArrayEquals(new double[] {18, -200, 24}, BlockPace.of(1800, -200, 2400, 100, false), 1e-9);
        assertArrayEquals(new double[] {18, -2, 24}, BlockPace.of(1800, -200, 2400, 100, true), 1e-9);
    }

    @Test
    @DisplayName("Un engin en mouvement le reste : l'échelle seule ne le fait pas passer sous le seuil de la garde")
    void jamaisSousLeSeuil() {
        double[] lent = BlockPace.of(40, 0, 0, 100, false);
        assertTrue(lent[0] >= TerrainGuard.MIN_SPEED && lent[0] < 0.51, "0,4 bloc/s, tenu au seuil : " + lent[0]);
        assertEquals(new SectionKey(0L, 4, 0, 0), garde(63.5, lent), "il heurterait à 40 m/s un mur que personne ne voit");
        // À l'arrêt pour la garde, il l'est à toute échelle.
        assertEquals(0.3, BlockPace.of(0.3, 0, 0, 100, false)[0]);
        assertArrayEquals(new double[] {0, 0, 0}, BlockPace.of(0, 0, 0, 100, true));
    }

    @Test
    @DisplayName("La garde n'arrête l'engin que devant ce qu'il atteindra : 3 blocs en 0,1 s à 3 000 m/s et à l'échelle 100")
    void laGardeRegardeEnBlocs() {
        double[] allure = BlockPace.of(3000, 0, 0, 100, false);
        assertNull(garde(40, allure), "à 24 blocs du mur, il est à huit dixièmes de seconde");
        assertEquals(new SectionKey(0L, 4, 0, 0), garde(61, allure), "à 3 blocs, il l'atteint");
        assertEquals(new SectionKey(0L, 4, 0, 0), garde(40, new double[] {3000, 0, 0}),
                "prise pour des blocs, sa vitesse l'arrêtait là");

        TerrainGuard.Followed jusquA64 = (x, z) -> x < 4;
        assertFalse(TerrainGuard.leavesFollowed(40, 8, allure[0], allure[2], jusquA64));
        assertTrue(TerrainGuard.leavesFollowed(61, 8, allure[0], allure[2], jusquA64));
    }
}
