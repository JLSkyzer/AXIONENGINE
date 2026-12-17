package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.world.RailBlockPaths.End;
import dev.axion.world.RailBlockPaths.Path;
import dev.axion.world.RailBlockPaths.Placed;
import dev.axion.world.RailBlockPaths.Shape;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Les rails de Minecraft lus en voies (ADR-218 D2, Q3 ; T-394) : les dix formes, leurs raccords, les boucles, les
 * pentes raccordées en douceur, l'ordre indifférent.
 */
class RailBlockPathsTest {

    private static final double EPS = 1.0e-9;
    private static final double H = RailBlockPaths.RAIL_HEIGHT;

    private static void assertPoint(End end, double x, double y, double z) {
        assertEquals(x, end.x(), EPS, "x");
        assertEquals(y, end.y(), EPS, "y");
        assertEquals(z, end.z(), EPS, "z");
    }

    private static void assertTangent(End end, double x, double y, double z) {
        double n = Math.sqrt(x * x + y * y + z * z);
        assertEquals(x / n, end.tx(), EPS, "tx");
        assertEquals(y / n, end.ty(), EPS, "ty");
        assertEquals(z / n, end.tz(), EPS, "tz");
    }

    private static List<Path> paths(Placed... placed) {
        return RailBlockPaths.paths(List.of(placed));
    }

    @Test
    void chaqueFormeSeule() {
        // Nord −Z, sud +Z, est +X, ouest −X ; le rail plat à 1/16 de bloc ; une pente monte d'un bloc.
        record Attendu(Shape shape, double[] a, double[] b) {}
        // Une voie ouverte part de son bout libre le plus petit (x, puis y, puis z).
        List<Attendu> formes = List.of(
                new Attendu(Shape.NORTH_SOUTH, new double[] {0.5, H, 0}, new double[] {0.5, H, 1}),
                new Attendu(Shape.EAST_WEST, new double[] {0, H, 0.5}, new double[] {1, H, 0.5}),
                new Attendu(Shape.ASCENDING_EAST, new double[] {0, H, 0.5}, new double[] {1, 1 + H, 0.5}),
                new Attendu(Shape.ASCENDING_WEST, new double[] {0, 1 + H, 0.5}, new double[] {1, H, 0.5}),
                new Attendu(Shape.ASCENDING_NORTH, new double[] {0.5, H, 1}, new double[] {0.5, 1 + H, 0}),
                new Attendu(Shape.ASCENDING_SOUTH, new double[] {0.5, H, 0}, new double[] {0.5, 1 + H, 1}),
                new Attendu(Shape.SOUTH_EAST, new double[] {0.5, H, 1}, new double[] {1, H, 0.5}),
                new Attendu(Shape.SOUTH_WEST, new double[] {0, H, 0.5}, new double[] {0.5, H, 1}),
                new Attendu(Shape.NORTH_WEST, new double[] {0, H, 0.5}, new double[] {0.5, H, 0}),
                new Attendu(Shape.NORTH_EAST, new double[] {0.5, H, 0}, new double[] {1, H, 0.5}));
        assertEquals(10, Shape.values().length);
        for (Attendu attendu : formes) {
            List<Path> voies = paths(new Placed(0, 0, 0, attendu.shape()));
            assertEquals(1, voies.size(), attendu.shape().name());
            Path voie = voies.get(0);
            assertFalse(voie.closed());
            assertEquals(2, voie.ends().size());
            End debut = voie.ends().get(0);
            End fin = voie.ends().get(1);
            assertPoint(debut, attendu.a()[0], attendu.a()[1], attendu.a()[2]);
            assertPoint(fin, attendu.b()[0], attendu.b()[1], attendu.b()[2]);
            // La tangente de départ entre dans le bloc, celle d'arrivée en sort ; le haut est +Y.
            double dx = attendu.b()[0] - attendu.a()[0];
            double dz = attendu.b()[2] - attendu.a()[2];
            double dy = attendu.b()[1] - attendu.a()[1];
            if (attendu.shape().name().startsWith("ASCENDING") || attendu.shape() == Shape.NORTH_SOUTH
                    || attendu.shape() == Shape.EAST_WEST) {
                // Droite ou pente : la tangente suit la corde.
                assertTangent(debut, dx, dy, dz);
                assertTangent(fin, dx, dy, dz);
            } else {
                // Un quart de cercle : la tangente est l'axe du bord qu'il traverse.
                assertEquals(0.0, debut.ty(), EPS);
                assertEquals(1.0, Math.abs(debut.tx()) + Math.abs(debut.tz()), EPS);
                assertEquals(0.0, debut.tx() * fin.tx() + debut.tz() * fin.tz(), EPS, "un quart de tour");
            }
            assertEquals(0.0, debut.ux(), EPS);
            assertEquals(1.0, debut.uy(), EPS);
            assertEquals(0.0, debut.uz(), EPS);
        }
    }

    @Test
    void uneLigneDroiteFaitUneVoie() {
        List<Path> voies = paths(
                new Placed(0, 64, 2, Shape.NORTH_SOUTH),
                new Placed(0, 64, 0, Shape.NORTH_SOUTH),
                new Placed(0, 64, 1, Shape.NORTH_SOUTH));
        assertEquals(1, voies.size());
        Path voie = voies.get(0);
        assertEquals(4, voie.ends().size());
        for (int k = 0; k < 4; k++) {
            assertPoint(voie.ends().get(k), 0.5, 64 + H, k);
            assertTangent(voie.ends().get(k), 0, 0, 1);
        }
    }

    @Test
    void quatreVirageFontUneBoucleFermee() {
        List<Path> voies = paths(
                new Placed(0, 0, 0, Shape.SOUTH_EAST),
                new Placed(1, 0, 0, Shape.SOUTH_WEST),
                new Placed(1, 0, 1, Shape.NORTH_WEST),
                new Placed(0, 0, 1, Shape.NORTH_EAST));
        assertEquals(1, voies.size());
        Path voie = voies.get(0);
        assertTrue(voie.closed());
        // Une boucle de quatre segments : quatre bouts, le dernier revient au premier.
        assertEquals(4, voie.ends().size());
        for (int k = 0; k < 4; k++) {
            End a = voie.ends().get(k);
            End b = voie.ends().get((k + 1) % 4);
            // Chaque segment est un quart de cercle : ses deux tangentes sont orthogonales.
            assertEquals(0.0, a.tx() * b.tx() + a.tz() * b.tz(), EPS);
        }
    }

    @Test
    void unePenteSeRaccordeEnDouceur() {
        // Plat, montée vers l'est, plat un bloc plus haut.
        List<Path> voies = paths(
                new Placed(0, 0, 0, Shape.EAST_WEST),
                new Placed(1, 0, 0, Shape.ASCENDING_EAST),
                new Placed(2, 1, 0, Shape.EAST_WEST));
        assertEquals(1, voies.size());
        Path voie = voies.get(0);
        assertEquals(4, voie.ends().size());
        // Parcourue d'est en ouest ou d'ouest en est : on la lit dans le sens où elle monte.
        List<End> ends = new ArrayList<>(voie.ends());
        if (ends.get(0).x() > ends.get(3).x()) {
            Collections.reverse(ends);
            ends.replaceAll(RailBlockPaths::reversed);
        }
        assertPoint(ends.get(0), 0, H, 0.5);
        assertPoint(ends.get(1), 1, H, 0.5);
        assertPoint(ends.get(2), 2, 1 + H, 0.5);
        assertPoint(ends.get(3), 3, 1 + H, 0.5);
        // Bouts libres : la pente du bloc ; raccords : la moitié de la pente, entre plat et montée.
        assertTangent(ends.get(0), 1, 0, 0);
        assertTangent(ends.get(1), 1, 0.5, 0);
        assertTangent(ends.get(2), 1, 0.5, 0);
        assertTangent(ends.get(3), 1, 0, 0);
    }

    @Test
    void deuxPentesDeSuiteGardentLeurPente() {
        List<Path> voies = paths(
                new Placed(0, 0, 0, Shape.ASCENDING_SOUTH),
                new Placed(0, 1, 1, Shape.ASCENDING_SOUTH));
        assertEquals(1, voies.size());
        for (End end : voies.get(0).ends()) {
            assertEquals(Math.sqrt(0.5), Math.abs(end.ty()), EPS);
        }
    }

    @Test
    void desRailsSeparesFontDesVoiesSeparees() {
        List<Path> voies = paths(
                new Placed(0, 0, 0, Shape.NORTH_SOUTH),
                new Placed(5, 0, 0, Shape.NORTH_SOUTH),
                // Côte à côte mais parallèles : aucun bout en commun.
                new Placed(1, 0, 0, Shape.NORTH_SOUTH));
        assertEquals(3, voies.size());
    }

    @Test
    void troisBoutsAuMemePointNeSeRaccordentPas() {
        // Une droite, un virage et le haut d'une pente arrivent au même point (1, 1/16, 0,5) : sans forme qui dise
        // lequel passe, aucun raccord.
        List<Path> voies = paths(
                new Placed(0, 0, 0, Shape.EAST_WEST),
                new Placed(1, 0, 0, Shape.NORTH_WEST),
                new Placed(1, -1, 0, Shape.ASCENDING_WEST));
        assertEquals(3, voies.size());
        // Sans la pente, la droite et le virage se raccordent.
        assertEquals(1, paths(new Placed(0, 0, 0, Shape.EAST_WEST), new Placed(1, 0, 0, Shape.NORTH_WEST)).size());
    }

    @Test
    void uneSecondeFormeAuMemeBlocRemplaceLaPremiere() {
        List<Path> voies = paths(
                new Placed(0, 0, 0, Shape.EAST_WEST),
                new Placed(1, 0, 0, Shape.NORTH_WEST),
                new Placed(1, 0, 0, Shape.NORTH_SOUTH));
        assertEquals(2, voies.size());
    }

    @Test
    void lOrdreDeLectureNeChangeRien() {
        List<Placed> rails = new ArrayList<>();
        for (int x = 0; x < 6; x++) {
            rails.add(new Placed(x, 0, 0, Shape.EAST_WEST));
            rails.add(new Placed(x, 0, 5, Shape.EAST_WEST));
        }
        rails.add(new Placed(6, 0, 0, Shape.SOUTH_WEST));
        rails.add(new Placed(-1, 0, 0, Shape.SOUTH_EAST));
        for (int z = 1; z < 5; z++) {
            rails.add(new Placed(6, 0, z, Shape.NORTH_SOUTH));
            rails.add(new Placed(-1, 0, z, Shape.NORTH_SOUTH));
        }
        rails.add(new Placed(6, 0, 5, Shape.NORTH_WEST));
        rails.add(new Placed(-1, 0, 5, Shape.NORTH_EAST));
        List<Path> attendu = RailBlockPaths.paths(rails);
        assertEquals(1, attendu.size());
        assertTrue(attendu.get(0).closed());
        assertEquals(rails.size(), attendu.get(0).ends().size());
        Random hasard = new Random(218);
        for (int k = 0; k < 10; k++) {
            List<Placed> melange = new ArrayList<>(rails);
            Collections.shuffle(melange, hasard);
            assertEquals(attendu, RailBlockPaths.paths(melange));
        }
    }
}
