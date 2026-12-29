package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * T-1290 : un mod qui impose une vitesse n'annule pas l'arrêt de R-649, et sa demande devient la course à reprendre (A391) ;
 * une vitesse verticale demandée pendant l'attente n'est pas perdue, l'horizontale suivant la même règle (précision du
 * 2026-12-29).
 */
class ImposedVelocityTest {

    private static final float[] ARRET = {0f, 0f, 0f};
    private static final float[] VITE = {300f, 0f, 0f};
    private static final float[] AILLEURS = {0f, 0f, -80f};
    private static final float[] TOURNE = {0f, 1f, 0f};
    private static final float[] CHUTE = {0f, -35f, 0f};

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
        vitesse.ask(ARRET, null);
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

    @Test
    void unEnginQuiArriveGardeLaVitesseVerticaleDemandee() {
        ImposedVelocity vitesse = new ImposedVelocity();
        vitesse.hold();
        vitesse.ask(CHUTE, null);
        assertArrayEquals(ARRET, vitesse.take()[0], "tenu : l'arrêt l'emporte, la garde n'est pas rouverte");
        float[][] refuse = vitesse.takeRefused();
        assertArrayEquals(CHUTE, refuse[0], "la demande attend la reprise");
        float[] courseGardee = ARRET.clone();
        float[] reprise = ImposedVelocity.linear(courseGardee, refuse[0]);
        assertArrayEquals(CHUTE, reprise, "elle ne retombe plus sur zéro");
        assertNotSame(courseGardee, reprise, "TrajectoryRuntime y lit que la demande a compté");
        assertArrayEquals(ARRET, courseGardee, "la course gardée n'est pas modifiée");
    }

    @Test
    void laRepriseRendLaVerticaleDemandeeAvecLaCourseDAvant() {
        ImposedVelocity vitesse = new ImposedVelocity();
        vitesse.giveBack(VITE, ARRET);
        vitesse.ask(CHUTE, null);
        assertArrayEquals(new float[] {300f, -35f, 0f}, vitesse.take()[0]);
    }

    @Test
    void laVerticaleSeuleEtLaVerticaleAvecUneHorizontaleSousLeSeuil() {
        float[] kept = {10f, 2f, 5f};
        assertArrayEquals(new float[] {10f, -35f, 5f}, ImposedVelocity.linear(kept, CHUTE), "verticale seule");
        assertArrayEquals(new float[] {10f, 4f, 5f}, ImposedVelocity.linear(kept, new float[] {0f, 4f, 0f}), "vers le haut");
        float[] lente = {0.3f, -35f, 0.2f};
        assertArrayEquals(new float[] {10f, -35f, 5f}, ImposedVelocity.linear(kept, lente),
                "l'horizontale sous le seuil est celle d'avant, la verticale demandée");
        assertArrayEquals(new float[] {10f, 2f, 5f}, kept, "la course gardée n'est pas modifiée");
    }

    @Test
    void uneHorizontaleAuDessusDuSeuilEstReprisePleine() {
        float[] kept = {10f, 2f, 5f};
        float[] vive = {0f, -3f, 0.5f};
        assertSame(vive, ImposedVelocity.linear(kept, vive), "0,5 m/s exactement avance");
        float[] platDemande = {0f, 0f, -80f};
        assertSame(platDemande, ImposedVelocity.linear(kept, platDemande), "une verticale nulle y est demandée aussi");
        assertArrayEquals(new float[] {10f, 2f, 5f},
                ImposedVelocity.linear(kept, new float[] {0f, 0f, 0.49f}), "juste sous le seuil, rien ne compte");
    }

    @Test
    void uneDemandeNulleOuAbsenteLaisseLaCourseGardee() {
        float[] kept = {10f, 2f, 5f};
        assertSame(kept, ImposedVelocity.linear(kept, null));
        assertSame(kept, ImposedVelocity.linear(kept, ARRET), "l'arrêt lu et redit ne change rien");
        assertSame(kept, ImposedVelocity.linear(kept, new float[] {0.1f, 0f, -0.1f}), "sous le seuil, sans verticale");
        assertSame(kept, ImposedVelocity.linear(kept, new float[] {0.1f, -0f, 0.1f}), "un zéro négatif est un zéro");
    }

    @Test
    void uneDemandeNonFinieNeCompteQuePourCeQuiEstFini() {
        float[] kept = {10f, 2f, 5f};
        float nan = Float.NaN;
        float inf = Float.POSITIVE_INFINITY;
        assertSame(kept, ImposedVelocity.linear(kept, new float[] {0f, nan, 0f}), "verticale NaN");
        assertSame(kept, ImposedVelocity.linear(kept, new float[] {0f, inf, 0f}), "verticale infinie");
        assertSame(kept, ImposedVelocity.linear(kept, new float[] {0f, -inf, 0f}), "verticale infinie négative");
        assertSame(kept, ImposedVelocity.linear(kept, new float[] {inf, 0f, 0f}), "horizontale infinie");
        assertSame(kept, ImposedVelocity.linear(kept, new float[] {nan, 0f, nan}), "horizontale NaN");
        assertArrayEquals(new float[] {10f, -35f, 5f}, ImposedVelocity.linear(kept, new float[] {nan, -35f, 0f}),
                "horizontale NaN : la verticale finie compte seule");
        assertArrayEquals(new float[] {300f, 2f, 0f}, ImposedVelocity.linear(kept, new float[] {300f, nan, 0f}),
                "horizontale qui avance, verticale NaN : celle d'avant");
        assertArrayEquals(new float[] {0f, 2f, -80f}, ImposedVelocity.linear(kept, new float[] {0f, inf, -80f}));
    }

    @Test
    void lHorizontaleQuiAvanceEstCelleDeLaGardeDuTerrain() {
        assertTrue(ImposedVelocity.advances(VITE));
        assertTrue(ImposedVelocity.advances(new float[] {0.3f, 0f, 0.4f}), "0,5 m/s sur la diagonale");
        assertFalse(ImposedVelocity.advances(new float[] {0.3f, 0f, 0.39f}));
        assertFalse(ImposedVelocity.advances(CHUTE), "une chute n'avance pas");
        assertFalse(ImposedVelocity.advances(null));
        assertFalse(ImposedVelocity.advances(new float[] {Float.NaN, 0f, 300f}));
        assertFalse(ImposedVelocity.advances(new float[] {0f, 0f, Float.POSITIVE_INFINITY}));
    }
}
