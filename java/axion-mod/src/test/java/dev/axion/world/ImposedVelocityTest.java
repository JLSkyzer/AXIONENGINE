package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** T-1290 : un mod qui impose une vitesse n'annule pas l'arrêt de R-649, et sa demande devient la course à reprendre (A391). */
class ImposedVelocityTest {

    private static final float[] ARRET = {0f, 0f, 0f};
    private static final float[] VITE = {300f, 0f, 0f};
    private static final float[] AILLEURS = {0f, 0f, -80f};
    private static final float[] TOURNE = {0f, 1f, 0f};

    @Test
    void sansAttenteLaDemandeDuModPasse() {
        ImposedVelocity vitesse = new ImposedVelocity();
        assertNull(vitesse.take(), "rien de demandé");
        vitesse.ask(VITE, null);
        vitesse.ask(null, TOURNE);
        float[][] pris = vitesse.take();
        assertArrayEquals(VITE, pris[0]);
        assertArrayEquals(TOURNE, pris[1]);
        assertNull(vitesse.take(), "une fois");
        assertNull(vitesse.takeRefused(), "rien de refusé");
    }

    @Test
    void lArretLEmporteDansLesDeuxOrdres() {
        for (boolean modApres : new boolean[] {true, false}) {
            ImposedVelocity vitesse = new ImposedVelocity();
            if (modApres) {
                vitesse.hold();
                vitesse.ask(VITE, null);
            } else {
                vitesse.ask(VITE, null);
                vitesse.hold();
            }
            float[][] pris = vitesse.take();
            assertArrayEquals(ARRET, pris[0], "tenu");
            assertArrayEquals(ARRET, pris[1], "tenu");
            float[][] refuse = vitesse.takeRefused();
            assertArrayEquals(VITE, refuse[0], "gardé pour la reprise");
            assertNull(refuse[1]);
            assertNull(vitesse.takeRefused(), "une fois");
            assertNull(vitesse.take(), "la demande refusée ne part pas au pas suivant");
        }
    }

    @Test
    void laRepriseRendLaCourseSaufSiLeModEnDemandeUneAutre() {
        ImposedVelocity vitesse = new ImposedVelocity();
        vitesse.giveBack(VITE, ARRET);
        assertArrayEquals(VITE, vitesse.take()[0]);
        vitesse.giveBack(VITE, ARRET);
        vitesse.ask(new float[] {0f, 2f, 0f}, null);
        assertArrayEquals(VITE, vitesse.take()[0], "un mod qui redit l'arrêt lu ne l'annule pas");
        vitesse.giveBack(VITE, ARRET);
        vitesse.ask(AILLEURS, TOURNE);
        float[][] pris = vitesse.take();
        assertArrayEquals(AILLEURS, pris[0], "une autre course l'emporte");
        assertArrayEquals(TOURNE, pris[1]);
    }

    @Test
    void leCorpsPartiSeulCeQueLeModDemandeAttend() {
        ImposedVelocity vitesse = new ImposedVelocity();
        vitesse.hold();
        vitesse.ask(VITE, null);
        vitesse.forgetEngine();
        assertArrayEquals(VITE, vitesse.take()[0]);
    }
}
