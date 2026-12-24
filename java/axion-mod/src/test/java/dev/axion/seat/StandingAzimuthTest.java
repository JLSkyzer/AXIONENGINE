package dev.axion.seat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-209, tranche 7 : l'azimut d'un occupant debout dans le repère de son siège. */
class StandingAzimuthTest {

    @Test
    @DisplayName("T-1151 : un azimut fait l'aller-retour sur un octet, à un demi-pas près, tours compris")
    void surUnOctet() {
        for (float degres = -720f; degres <= 720f; degres += 0.37f) {
            int pas = StandingAzimuth.steps(degres);
            assertEquals(pas, pas & 0xFF, "un octet");
            assertEquals(0f, StandingAzimuth.wrap(StandingAzimuth.degrees(pas) - degres), 360f / 512 + 1e-3f, "" + degres);
        }
        assertEquals(-180f, StandingAzimuth.degrees(StandingAzimuth.steps(180f)));
    }

    @Test
    @DisplayName("T-1151 : le corps reste sous 50° d'écart, suit la tête au-delà, et se tourne vers elle pendant un coup")
    void leCorpsSuitLaTete() {
        assertEquals(10f, StandingAzimuth.follow(10f, 55f, false), 1e-4f, "45° : il ne bouge pas");
        assertEquals(30f, StandingAzimuth.follow(10f, 80f, false), 1e-4f, "à 50° de la tête");
        assertEquals(-30f, StandingAzimuth.follow(-10f, -80f, false), 1e-4f);
        assertEquals(-140f, StandingAzimuth.follow(175f, -90f, false), 1e-4f, "par le plus court, au travers de 180°");
        assertEquals(22f, StandingAzimuth.follow(10f, 50f, true), 1e-4f, "un coup : 0,3 de l'écart");
    }

    @Test
    @DisplayName("T-1151 : entre deux azimuts, le plus court chemin")
    void parLePlusCourt() {
        assertEquals(-175f, StandingAzimuth.between(170f, -160f, 0.5f), 1e-4f);
        assertEquals(20f, StandingAzimuth.between(10f, 30f, 0.5f), 1e-4f);
    }
}
