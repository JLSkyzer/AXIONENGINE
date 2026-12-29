package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.TerrainAhead;
import dev.axion.world.TerrainGuard.Followed;
import java.util.List;
import java.util.OptionalDouble;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** T-1310 : jusqu'où le terrain devant un engin est prêt, par le test même de R-649 (CAP-130, ADR-233). */
class TerrainAheadTest {

    private static final double DELTA = 1e-9;

    /** Le monde ne suit rien à partir du chunk x = 2, soit à partir du bloc 32. */
    private static final Followed AVANT_LE_DEUX = (x, z) -> x < 2;

    @Test
    void laDistanceEstCelleDuBordDuChunkNonSuivi() {
        OptionalDouble d = TerrainGuard.firstUnfollowed(5, 8, 40, 0, 100, AVANT_LE_DEUX);
        assertEquals(27.0, d.orElseThrow(), DELTA, "de x = 5 au bord x = 32");
    }

    @Test
    void laDistanceEstCelleDuBordEtNonCelleDuPasDEchantillon() {
        assertEquals(26.5, TerrainGuard.firstUnfollowed(5.5, 8, 40, 0, 100, AVANT_LE_DEUX).orElseThrow(), DELTA,
                "le bord x = 32 est à 26,5 blocs ; le pas d'un bloc le verrait en 27");
        assertEquals(26.5, TerrainGuard.firstUnfollowed(5.5, 8, 400, 0, 100, AVANT_LE_DEUX).orElseThrow(), DELTA,
                "la distance ne dépend pas de la vitesse");
    }

    @Test
    void laDistanceSeLitDansLeSensDeLaVitesse() {
        Followed apresLeZero = (x, z) -> x >= 1;
        // Place x = 40 (chunk 2) vers l'ouest : le chunk 0 s'étend jusqu'à x = 16.
        assertEquals(24.0, TerrainGuard.firstUnfollowed(40, 8, -10, 0, 100, apresLeZero).orElseThrow(), DELTA);
        // Vers l'est, le chunk 0 est derrière : rien devant.
        assertTrue(TerrainGuard.firstUnfollowed(40, 8, 10, 0, 100, apresLeZero).isEmpty());
    }

    @Test
    void enDiagonaleLaDistanceSeMesureLeLongDuRayon() {
        // Place (8, 8), vitesse (30, 40) : direction (0,6 ; 0,8). Le bord z = 16 est atteint à 10 blocs, en x = 14 : chunk (0, 1).
        Followed sansLeUn = (x, z) -> !(x == 0 && z == 1);
        assertEquals(10.0, TerrainGuard.firstUnfollowed(8, 8, 30, 40, 100, sansLeUn).orElseThrow(), 1e-6);
    }

    @Test
    void auDelaDeLHorizonToutEstPret() {
        assertTrue(TerrainGuard.firstUnfollowed(5, 8, 40, 0, 26, AVANT_LE_DEUX).isEmpty(), "le bord est à 27 blocs, l'horizon à 26");
        assertEquals(27.0, TerrainGuard.firstUnfollowed(5, 8, 40, 0, 27, AVANT_LE_DEUX).orElseThrow(), DELTA,
                "à l'horizon même, le chunk est atteint");
    }

    @Test
    void unEnginImmobileOuLentNALienDevantLui() {
        assertTrue(TerrainGuard.firstUnfollowed(31.5, 8, 0, 0, 100, AVANT_LE_DEUX).isEmpty(), "vitesse nulle");
        assertTrue(TerrainGuard.firstUnfollowed(31.5, 8, 0.4, 0, 100, AVANT_LE_DEUX).isEmpty(),
                "sous le seuil où le serveur retient encore");
        assertEquals(TerrainGuard.MIN_SPEED, Assembly.MIN_TERRAIN_SPEED, "le seuil de l'API est celui de la garde");
        assertFalse(TerrainGuard.firstUnfollowed(31.5, 8, 0.5, 0, 100, AVANT_LE_DEUX).isEmpty(), "au seuil, il compte");
    }

    @Test
    void leChunkOuIlEstDejaNeCompteJamais() {
        Followed rien = (x, z) -> false;
        assertTrue(TerrainGuard.firstUnfollowed(8, 8, 10, 0, 7, rien).isEmpty(), "il reste dans son chunk");
        assertEquals(8.0, TerrainGuard.firstUnfollowed(8, 8, 10, 0, 20, rien).orElseThrow(), DELTA, "le suivant, oui, à son bord");
    }

    @Test
    void uneEntreeNonFinieOuUnHorizonNulNeLitRien() {
        assertTrue(TerrainGuard.firstUnfollowed(Double.NaN, 8, 40, 0, 100, AVANT_LE_DEUX).isEmpty());
        assertTrue(TerrainGuard.firstUnfollowed(5, 8, Double.NaN, 0, 100, AVANT_LE_DEUX).isEmpty());
        assertTrue(TerrainGuard.firstUnfollowed(5, 8, Double.POSITIVE_INFINITY, 0, 100, AVANT_LE_DEUX).isEmpty());
        assertTrue(TerrainGuard.firstUnfollowed(5, 8, 40, 0, 0, AVANT_LE_DEUX).isEmpty());
        assertTrue(TerrainGuard.firstUnfollowed(5, 8, 40, 0, Double.NaN, AVANT_LE_DEUX).isEmpty());
    }

    @Test
    void unChunkTraverseEnEntierSurUnPasCompte() {
        Followed saufLeUn = (x, z) -> x != 1;
        assertEquals(1.0, TerrainGuard.firstUnfollowed(15, 8, 300, 0, 40, saufLeUn).orElseThrow(), DELTA);
    }

    @Test
    void leGroupeVautSonMembreLePlusProche() {
        List<double[]> groupe = List.of(
                new double[] {5, 8, 40, 0},
                new double[] {20, 8, 40, 0},
                new double[] {5, 8, -40, 0});
        OptionalDouble d = TerrainGuard.unreadyDistance(100, groupe, AVANT_LE_DEUX);
        assertEquals(12.0, d.orElseThrow(), DELTA, "le membre de tête, de x = 20 au bord x = 32");
        assertTrue(TerrainGuard.unreadyDistance(100, List.of(new double[] {5, 8, -40, 0}), AVANT_LE_DEUX).isEmpty());
        assertTrue(TerrainGuard.unreadyDistance(100, List.of(), AVANT_LE_DEUX).isEmpty(), "un groupe sans membre n'a rien devant");
    }

    @Test
    void lHorizonHorsDomaineEstRefuse() {
        List<double[]> groupe = List.of(new double[] {5, 8, 40, 0});
        assertThrows(IllegalArgumentException.class, () -> TerrainGuard.unreadyDistance(0, groupe, AVANT_LE_DEUX));
        assertThrows(IllegalArgumentException.class, () -> TerrainGuard.unreadyDistance(-1, groupe, AVANT_LE_DEUX));
        assertThrows(IllegalArgumentException.class, () -> TerrainGuard.unreadyDistance(Double.NaN, groupe, AVANT_LE_DEUX));
        assertThrows(IllegalArgumentException.class,
                () -> TerrainGuard.unreadyDistance(TerrainGuard.MAX_HORIZON_BLOCKS + 1, groupe, AVANT_LE_DEUX));
        assertEquals(TerrainGuard.MAX_HORIZON_BLOCKS, Assembly.MAX_TERRAIN_HORIZON, "l'horizon de l'API est celui de la marche");
        TerrainGuard.unreadyDistance(TerrainGuard.MAX_HORIZON_BLOCKS, groupe, AVANT_LE_DEUX);
    }

    @Test
    void lHorizonLePlusLointainVoitUnChunkAMilleBlocs() {
        Followed avantLeSoixante = (x, z) -> x < 60;
        assertEquals(955.0, TerrainGuard.firstUnfollowed(5, 8, 400, 0, TerrainGuard.MAX_HORIZON_BLOCKS, avantLeSoixante)
                .orElseThrow(), DELTA, "le bord x = 960 est à 955 blocs");
    }

    /**
     * La garde R-649 d'avant CAP-130, recopiée telle quelle : la lecture partage sa marche, la garde ne change pas. Le test
     * fait foi si quelqu'un touche à l'une sans l'autre.
     */
    private static boolean gardeDAvant(double x, double z, double vx, double vz, Followed followed) {
        double speed = Math.hypot(vx, vz);
        if (!Double.isFinite(x) || !Double.isFinite(z) || !Double.isFinite(speed) || speed < 0.5) {
            return false;
        }
        int hereX = WorldTileGeometry.sectionOfWorld(x);
        int hereZ = WorldTileGeometry.sectionOfWorld(z);
        int lastX = hereX;
        int lastZ = hereZ;
        double reach = speed * 0.1 + 1.0;
        int steps = (int) Math.min(1024, Math.ceil(reach / 1.0));
        for (int i = 1; i <= steps; i++) {
            double along = Math.min(reach, i * 1.0) / speed;
            int chunkX = WorldTileGeometry.sectionOfWorld(x + vx * along);
            int chunkZ = WorldTileGeometry.sectionOfWorld(z + vz * along);
            if (chunkX == lastX && chunkZ == lastZ) {
                continue;
            }
            lastX = chunkX;
            lastZ = chunkZ;
            if ((chunkX != hereX || chunkZ != hereZ) && !followed.follows(chunkX, chunkZ)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void laGardeNAPasChangeSurDesMilliersDeCas() {
        Random random = new Random(649);
        for (int i = 0; i < 20_000; i++) {
            long mask = random.nextLong();
            Followed followed = (cx, cz) -> ((mask >>> (Math.floorMod(cx, 8) * 8 + Math.floorMod(cz, 8))) & 1) != 0;
            double x = (random.nextDouble() - 0.5) * 200;
            double z = (random.nextDouble() - 0.5) * 200;
            double speed = Math.pow(10, random.nextDouble() * 3.5 - 0.5);
            double angle = random.nextDouble() * Math.PI * 2;
            double vx = Math.cos(angle) * speed;
            double vz = Math.sin(angle) * speed;
            assertEquals(gardeDAvant(x, z, vx, vz, followed), TerrainGuard.leavesFollowed(x, z, vx, vz, followed),
                    "x=" + x + " z=" + z + " v=(" + vx + ", " + vz + ")");
        }
    }

    @Test
    void laDistanceTombeSurLeBordDuChunkTrouve() {
        Random random = new Random(1296);
        for (int i = 0; i < 20_000; i++) {
            long mask = random.nextLong();
            Followed followed = (cx, cz) -> ((mask >>> (Math.floorMod(cx, 8) * 8 + Math.floorMod(cz, 8))) & 1) != 0;
            double x = (random.nextDouble() - 0.5) * 200;
            double z = (random.nextDouble() - 0.5) * 200;
            double speed = 0.5 + random.nextDouble() * 400;
            double angle = random.nextDouble() * Math.PI * 2;
            double vx = Math.cos(angle) * speed;
            double vz = Math.sin(angle) * speed;
            double horizon = 1 + random.nextDouble() * 500;
            OptionalDouble found = TerrainGuard.firstUnfollowed(x, z, vx, vz, horizon, followed);
            if (found.isEmpty()) {
                continue;
            }
            double d = found.getAsDouble();
            assertTrue(d >= 0 && d <= horizon, "dans l'horizon : " + d);
            double ux = vx / speed;
            double uz = vz / speed;
            int cx = WorldTileGeometry.sectionOfWorld(x + ux * (d + 1e-6));
            int cz = WorldTileGeometry.sectionOfWorld(z + uz * (d + 1e-6));
            assertFalse(followed.follows(cx, cz), "juste après la distance, le chunk n'est pas suivi");
            int avantX = WorldTileGeometry.sectionOfWorld(x + ux * (d - 1e-6));
            int avantZ = WorldTileGeometry.sectionOfWorld(z + uz * (d - 1e-6));
            assertTrue(avantX != cx || avantZ != cz, "juste avant la distance, l'entité n'est pas encore dans ce chunk : " + d);
            assertTrue(cx != WorldTileGeometry.sectionOfWorld(x) || cz != WorldTileGeometry.sectionOfWorld(z),
                    "et ce n'est pas celui où l'entité est");
        }
    }

    @Test
    void laLectureDeLApiSeValide() {
        TerrainAhead pret = new TerrainAhead(50, 50, true);
        assertTrue(pret.ready());
        TerrainAhead bloque = new TerrainAhead(50, 12.5, false);
        assertFalse(bloque.ready());
        new TerrainAhead(50, 50, false);
        new TerrainAhead(50, 0, false);
        assertThrows(IllegalArgumentException.class, () -> new TerrainAhead(50, 12, true));
        assertThrows(IllegalArgumentException.class, () -> new TerrainAhead(50, 51, false));
        assertThrows(IllegalArgumentException.class, () -> new TerrainAhead(50, -1, false));
        assertThrows(IllegalArgumentException.class, () -> new TerrainAhead(0, 0, true));
        assertThrows(IllegalArgumentException.class, () -> new TerrainAhead(Assembly.MAX_TERRAIN_HORIZON + 1, 1, false));
        assertThrows(IllegalArgumentException.class, () -> new TerrainAhead(50, Double.NaN, false));
    }
}
