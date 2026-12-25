package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.axion.world.TerrainGuard.Probe;
import dev.axion.world.WorldTilePlanner.SectionKey;
import org.junit.jupiter.api.Test;

/** T-486 : le véhicule qui devance le terrain s'arrête avant la section non prête (ADR-212 Q2, R-648). */
class TerrainGuardTest {

    /** La section (2, 0, 0) n'est pas prête : de x = 32 à 48. */
    private static final Probe MUR = (x, y, z) -> x == 2 && y == 0 && z == 0;

    /** Une boîte de 2 blocs posée de x = 28 à 30, y = 4 à 6, z = 4 à 6. */
    private static final double[] BOITE = {28, 4, 4, 30, 6, 6};

    @Test
    void ilSArreteDevantLaSectionQuIlAtteindraitAuProchainTick() {
        // À 40 m/s vers l'est : 4 blocs en 0,1 s, plus la marge d'un bloc : le bord avant atteint 35.
        assertEquals(new SectionKey(0L, 2, 0, 0), TerrainGuard.blocking(0L, BOITE, 40, 0, 0, MUR));
    }

    @Test
    void troisBlocsAvantIlPasseEncore() {
        // À 10 m/s : 1 bloc en 0,1 s, plus la marge : 32 n'est pas atteint.
        assertNull(TerrainGuard.blocking(0L, BOITE, 10, 0, 0, MUR));
    }

    @Test
    void enSEloignantIlNEstPasArrete() {
        double[] contre = {30.5, 4, 4, 31.9, 6, 6};
        assertNull(TerrainGuard.blocking(0L, contre, -40, 0, 0, MUR), "il recule, le mur est derrière");
        assertEquals(new SectionKey(0L, 2, 0, 0), TerrainGuard.blocking(0L, contre, 40, 0, 0, MUR));
    }

    @Test
    void aLArretRienNeLArrete() {
        double[] contre = {30.5, 4, 4, 31.9, 6, 6};
        assertNull(TerrainGuard.blocking(0L, contre, 0.2, 0, 0, MUR), "sous le seuil de vitesse");
    }

    @Test
    void uneSectionQuIlOccupeDejaNeLArretePas() {
        double[] dedans = {33, 4, 4, 35, 6, 6};
        assertNull(TerrainGuard.blocking(0L, dedans, 40, 0, 0, (x, y, z) -> x == 2 && y == 0 && z == 0),
                "il est déjà dedans : la physique l'en sort, l'arrêter l'y laisserait");
    }

    @Test
    void enDescenteLeSolNonPretLArrete() {
        double[] haut = {4, 18, 4, 6, 20, 6};
        Probe sol = (x, y, z) -> y == 0;
        assertEquals(new SectionKey(0L, 0, 0, 0), TerrainGuard.blocking(0L, haut, 0, -40, 0, sol));
    }

    /** R-649 : c'est la place de l'entité qui se range dans un chunk ; seul un chunk où elle entrerait compte. */
    @Test
    void ilNEntrePasDansUnChunkQuiNeSuitPasDEntite() {
        TerrainGuard.Followed avantLeDeux = (x, z) -> x < 2;
        // Place en x = 27 à 40 m/s : 27 + 4 + 1 = 32, le bord du chunk 2, est atteint ; à x = 26, non.
        assertEquals(true, TerrainGuard.leavesFollowed(27, 8, 40, 0, avantLeDeux));
        assertEquals(false, TerrainGuard.leavesFollowed(26, 8, 40, 0, avantLeDeux));
        assertEquals(false, TerrainGuard.leavesFollowed(27, 8, -40, 0, avantLeDeux), "il s'éloigne");
        assertEquals(false, TerrainGuard.leavesFollowed(27, 8, 0.2, 0, avantLeDeux), "sous le seuil de vitesse");
        assertEquals(false, TerrainGuard.leavesFollowed(33, 8, 10, 0, avantLeDeux), "il y est déjà");
        assertEquals(false, TerrainGuard.leavesFollowed(27, 8, Double.NaN, 0, avantLeDeux));
    }

    /** R-649 : à grande vitesse, un chunk traversé en entier dans l'avance compte autant que celui de l'arrivée. */
    @Test
    void unChunkTraverseEnUnTickCompteAussi() {
        TerrainGuard.Followed saufLeUn = (x, z) -> x != 1;
        assertEquals(true, TerrainGuard.leavesFollowed(15, 8, 300, 0, saufLeUn));
        assertEquals(true, TerrainGuard.leavesFollowed(8, 15, 0, 300, (x, z) -> z != 1));
    }

    @Test
    void uneVitesseNonFinieNeBloqueRien() {
        assertNull(TerrainGuard.blocking(0L, BOITE, Double.NaN, 0, 0, MUR));
        assertNull(TerrainGuard.blocking(0L, BOITE, Double.POSITIVE_INFINITY, 0, 0, MUR));
    }
}
