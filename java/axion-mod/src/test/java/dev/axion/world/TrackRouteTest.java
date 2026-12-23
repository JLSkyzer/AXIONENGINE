package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.world.RailBlockPaths.End;
import dev.axion.world.RailBlockPaths.Path;
import dev.axion.world.TrajectoryPlanner.Column;
import dev.axion.world.TrajectoryPlanner.Course;
import dev.axion.world.TrajectoryPlanner.Limits;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-518 (ADR-218 D8, tranche 4) : la trajectoire d'ADR-212 suit la voie au lieu de l'arc. */
class TrackRouteTest {

    private static final long MONDE = 1L;
    private static final Limits LARGE = new Limits(10.0, 1000, 10000, 1000);

    private static End bout(double x, double z, double tx, double tz) {
        return new End(x, 3, z, tx, 0, tz, 0, 1, 0, 0);
    }

    /** Une voie qui va 100 blocs vers l'est, puis tourne droit vers le sud sur 100 blocs. */
    private static Path equerre() {
        return new Path(List.of(bout(0, 0, 1, 0), bout(100, 0, 1, 0), bout(100, 100, 0, 1)), false);
    }

    private static Path boucle() {
        return new Path(List.of(bout(0, 0, 1, 0), bout(40, 0, 0, 1), bout(40, 40, -1, 0), bout(0, 40, 0, -1)), true);
    }

    @Test
    @DisplayName("le chemin part de la pose et suit la voie dans le sens de marche, sur la longueur demandée")
    void suitLaVoie() {
        double[] vers = TrackRoute.ahead(equerre(), 50, 3, 0, 1, 120);
        assertNotNull(vers);
        assertEquals(50, vers[0], 1e-9);
        assertEquals(100, vers[3], 1e-9, "le coude");
        assertEquals(100, vers[6], 1e-9);
        assertEquals(70, vers[8], 1e-9, "70 blocs après le coude, sur la branche sud (120 - 50 = 70)");
    }

    @Test
    @DisplayName("dans l'autre sens, la voie se remonte vers son premier bout")
    void dansLAutreSens() {
        double[] vers = TrackRoute.ahead(equerre(), 100, 3, 40, -1, 80);
        assertNotNull(vers);
        // 40 blocs jusqu'au coude, puis 40 vers l'ouest.
        assertEquals(100, vers[3], 1e-9);
        assertEquals(0, vers[5], 1e-9);
        assertEquals(60, vers[6], 1e-9);
    }

    @Test
    @DisplayName("au bout d'une voie ouverte, le chemin se prolonge droit selon la tangente du bout")
    void sePrologeDroitAuBout() {
        double[] vers = TrackRoute.ahead(equerre(), 100, 3, 90, 1, 50);
        assertNotNull(vers);
        int dernier = vers.length / 3 - 1;
        assertEquals(100, vers[3 * dernier], 1e-9);
        assertEquals(140, vers[3 * dernier + 2], 1e-9, "10 blocs de voie, 40 droit devant");
    }

    @Test
    @DisplayName("une voie fermée se reparcourt")
    void reparcourtLaBoucle() {
        double[] vers = TrackRoute.ahead(boucle(), 20, 3, 0, 1, 400);
        assertNotNull(vers);
        double longueur = 0;
        for (int i = 1; i < vers.length / 3; i++) {
            longueur += Math.hypot(vers[3 * i] - vers[3 * i - 3], vers[3 * i + 2] - vers[3 * i - 1]);
        }
        assertEquals(400, longueur, 1e-6, "deux tours et demi de 160 blocs");
    }

    @Test
    @DisplayName("sans sens ou sans longueur, pas de chemin")
    void sansSensPasDeChemin() {
        assertNull(TrackRoute.ahead(equerre(), 50, 3, 0, 0, 100));
        assertNull(TrackRoute.ahead(equerre(), 50, 3, 0, 1, 0));
        assertNull(TrackRoute.ahead(equerre(), Double.NaN, 3, 0, 1, 10));
    }

    private static List<Column> tenues(Course course) {
        return new TrajectoryPlanner().plan(List.of(course), LARGE, 0, 0, colonne -> false).hold();
    }

    @Test
    @DisplayName("le planificateur demande les colonnes du coude d'une voie en équerre, que l'arc tout droit ne touche pas")
    void lePlanificateurSuitLeChemin() {
        // 20 m/s vers l'est, à 8 blocs du coude ; la course tout droit file à l'est, le chemin tourne au sud.
        double[] route = TrackRoute.ahead(equerre(), 92, 3, 0, 1, 200);
        Course droite = new Course(MONDE, 92, 3, 0, 20, 0, 0, 0, 1.0, 1.0);
        Course suivie = new Course(MONDE, 92, 3, 0, 20, 0, 0, 0, 1.0, 1.0, false, route);
        List<Column> arc = tenues(droite);
        List<Column> voie = tenues(suivie);
        // Le chemin descend vers le sud : la colonne (6, 5), vers (100, 90), n'est que sur la voie.
        Column enBasDuCoude = new Column(MONDE, 6, 5);
        assertFalse(arc.contains(enBasDuCoude), "l'arc file à l'est");
        assertTrue(voie.contains(enBasDuCoude), "la voie tourne au sud : " + voie);
        // Et ce que l'arc demandait plus à l'est, la voie ne le demande pas.
        Column loinALEst = new Column(MONDE, 14, 0);
        assertTrue(arc.contains(loinALEst));
        assertFalse(voie.contains(loinALEst));
    }

    @Test
    @DisplayName("un chemin qui n'en est pas un est ignoré : la course garde son arc")
    void unCheminInvalideEstIgnore() {
        Course court = new Course(MONDE, 8, 3, 8, 20, 0, 0, 0, 1.0, 1.0, false, new double[] {1, 2, 3});
        assertNull(court.route());
        List<Double> xs = new ArrayList<>();
        tenues(court).forEach(c -> xs.add((double) c.x()));
        assertTrue(xs.contains(13.0), "l'arc vers l'est : " + xs);
    }
}
