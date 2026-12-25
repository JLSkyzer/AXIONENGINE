package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-168 D2, D5, sous-tranche 6c-C : la pose affichée du véhicule prédit. */
class PredictedTrackTest {

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    /** Un véhicule à {@code x}, qui file à 20 m/s le long de X : un bloc par tick. */
    private static AssemblyState a(double x) {
        return AssemblyState.of(new double[] {x, 64, 0}, IDENTITE, new float[] {20f, 0f, 0f}, new float[3], null, null,
                false);
    }

    private static PredictedTrack piste(int pas) {
        PredictedTrack piste = new PredictedTrack(new Interpolation(250, 2.0));
        for (int seq = 1; seq <= pas; seq++) {
            piste.advance(seq, a(seq), 1000);
        }
        return piste;
    }

    @Test
    @DisplayName("D2 : l'image se dessine entre les deux derniers pas, à sa fraction de tick ; un pas neuf ne saute pas")
    void continuite() {
        assertNull(new PredictedTrack(new Interpolation(250, 2.0)).sample(0.5, 0));
        PredictedTrack piste = piste(5);
        assertEquals(4.0, piste.sample(0.0, 1000).x(), 1e-3);
        assertEquals(4.5, piste.sample(0.5, 1000).x(), 1e-3);
        assertEquals(5.0, piste.sample(1.0, 1000).x(), 1e-3, "l'entité se pose à son dernier pas");
        // Le pas 6 : l'image qui suit part de là où la précédente finissait.
        piste.advance(6, a(6), 1000);
        assertEquals(5.0, piste.sample(0.0, 1000).x(), 1e-3);
    }

    @Test
    @DisplayName("D5 : un rejeu qui déplace le véhicule se résorbe en 200 ms, sans saut")
    void rejeuLisse() {
        PredictedTrack piste = piste(5);
        double avant = piste.sample(1.0, 1000).x();
        // Le serveur corrige : les ticks 4 et 5 étaient un demi-bloc trop loin.
        piste.replay(4, a(3.5), 1000);
        piste.replay(5, a(4.5), 1000);
        assertEquals(avant, piste.sample(1.0, 1000).x(), 1e-3, "rien ne saute à l'instant du rejeu");
        assertEquals(4.5 + 0.25, piste.sample(1.0, 1100).x(), 1e-3, "la moitié de l'écart résorbée en 100 ms");
        assertEquals(4.5, piste.sample(1.0, 1000 + Interpolation.CORRECTION_MILLIS).x(), 1e-3,
                "la pose rejouée, à 200 ms");
    }

    @Test
    @DisplayName("D5 : un rejeu qui réécrit l'avant-dernier tick ne fait pas sauter l'image en cours, dessinée entre deux")
    void rejeuEntreDeuxTicks() {
        PredictedTrack piste = piste(5);
        // L'image dessinée à mi-chemin du tick 4 au tick 5 ; le tick posé par l'entité, lui, ne compte pas.
        double image = piste.sample(0.5, 1000).x();
        piste.pose(1.0, 1000);
        // Le serveur corrige le tick 4 seul (le choc d'un proxy) : le 5 est réécrit à l'identique.
        piste.replay(4, a(3.4), 1000);
        piste.replay(5, a(5), 1000);
        assertEquals(image, piste.sample(0.5, 1000).x(), 1e-3, "l'image suivante part de là où l'autre était");
        assertEquals(4.2, piste.sample(0.5, 1000 + Interpolation.CORRECTION_MILLIS).x(), 1e-3,
                "puis rejoint la pose rejouée");
    }

    @Test
    @DisplayName("R-1682, D5 : après une correction acceptée sans rejeu, la piste qui recule se résorbe, sans saut")
    void acceptationLissee() {
        PredictedTrack piste = piste(5);
        double image = piste.sample(0.5, 1000).x();
        // Acceptée sans rejeu : le monde prédit repart de l'état du serveur, en retard ; son premier pas arrive un
        // bloc et demi derrière là où la piste en était.
        piste.advanceAfterAcceptance(6, a(4.0), 1000);
        assertEquals(image, piste.sample(0.0, 1000).x(), 1e-3, "l'image suivante part de là où l'autre était");
        assertEquals(4.25, piste.sample(0.0, 1100).x(), 1e-3, "l'écart se résorbe en 200 ms");
        assertEquals(4.0, piste.sample(0.0, 1000 + Interpolation.CORRECTION_MILLIS).x(), 1e-3);
    }

    @Test
    @DisplayName("21.7 : un écart au-delà de net.snap_threshold se téléporte")
    void teleportation() {
        PredictedTrack piste = piste(3);
        piste.replay(2, a(12), 1000);
        piste.replay(3, a(13), 1000);
        assertEquals(13.0, piste.sample(1.0, 1000).x(), 1e-3);
    }

    @Test
    @DisplayName("D5 : un décalage d'un tick se lisse à toute vitesse, sans que l'image recule ; vingt ticks se téléportent")
    void unTickDeDecalageSeLisseATouteVitesse() {
        for (double vitesse : new double[] {10, 39, 41, 60, 100, 150}) {
            double pas = vitesse * ServerClock.TICK_MILLIS / 1000.0;
            PredictedTrack piste = new PredictedTrack(new Interpolation(250, 2.0));
            for (int seq = 1; seq <= 5; seq++) {
                piste.advance(seq, file(seq * pas, vitesse), 1000);
            }
            double avant = piste.sample(1.0, 1000).x();
            // La cadence a tenu une entrée : le rejeu rend chaque tick un pas plus tôt.
            piste.replay(4, file(3 * pas, vitesse), 1000);
            piste.replay(5, file(4 * pas, vitesse), 1000);
            assertEquals(0, piste.snaps(), vitesse + " m/s : lissé, pas téléporté");
            assertEquals(avant, piste.sample(1.0, 1000).x(), 1e-2, vitesse + " m/s : rien ne saute");
            double image = avant;
            for (int seq = 6; seq <= 10; seq++) {
                double maintenant = 1000 + (seq - 5) * ServerClock.TICK_MILLIS;
                piste.advance(seq, file((seq - 1) * pas, vitesse), maintenant);
                double x = piste.sample(1.0, maintenant).x();
                assertTrue(x > image, vitesse + " m/s : l'image avance toujours");
                image = x;
            }
            assertEquals(9 * pas, image, 1e-2, vitesse + " m/s : la pose rejouée, à 200 ms");

            piste.replay(9, file(29 * pas, vitesse), 2000);
            piste.replay(10, file(30 * pas, vitesse), 2000);
            assertEquals(1, piste.snaps(), vitesse + " m/s : vingt ticks d'écart se téléportent encore");
        }
    }

    /** Un véhicule à {@code x}, qui file à {@code vitesse} m/s le long de X. */
    private static AssemblyState file(double x, double vitesse) {
        return AssemblyState.of(new double[] {x, 64, 0}, IDENTITE, new float[] {(float) vitesse, 0f, 0f}, new float[3],
                null, null, false);
    }

    @Test
    @DisplayName("D2 : le passage de l'interpolation à la pose prédite se résorbe en 200 ms")
    void depuisInterpolation() {
        PredictedTrack piste = new PredictedTrack(new Interpolation(250, 2.0));
        piste.advance(1, a(10), 1000);
        piste.advance(2, a(11), 1000);
        Interpolation.Pose interpolee = new Interpolation.Pose(9.0, 64, 0, IDENTITE, null, null,
                Interpolation.Mode.INTERPOLATED);
        piste.blendFrom(interpolee, 1.0, 1000);
        assertEquals(9.0, piste.sample(1.0, 1000).x(), 1e-3, "elle part de ce qui s'affichait");
        assertEquals(11.0, piste.sample(1.0, 1000 + Interpolation.CORRECTION_MILLIS).x(), 1e-3);
    }
}
