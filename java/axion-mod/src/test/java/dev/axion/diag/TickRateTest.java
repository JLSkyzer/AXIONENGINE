package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-192 D8, fiche 5.60 : le TPS d'un serveur distant, estimé de son heure telle qu'un client la voit. */
class TickRateTest {

    private static final long SECOND = 1_000_000_000L;

    private final TickRate rate = new TickRate();

    @Test
    @DisplayName("Rien avant une seconde de relevés")
    void tropTot() {
        assertTrue(rate.tps().isEmpty());
        rate.sample(100, 0);
        rate.sample(109, SECOND / 2);
        assertTrue(rate.tps().isEmpty());
    }

    @Test
    @DisplayName("Les ticks écoulés sur la durée écoulée")
    void moyenne() {
        rate.sample(100, 0);
        rate.sample(120, SECOND);
        assertEquals(20.0, rate.tps().orElseThrow(), 1e-9);
        rate.sample(130, 2 * SECOND);
        assertEquals(15.0, rate.tps().orElseThrow(), 1e-9);
    }

    @Test
    @DisplayName("Sur cinq secondes glissantes : ce qui est plus vieux ne compte plus")
    void fenetre() {
        rate.sample(0, 0);
        for (int second = 1; second <= 5; second++) {
            rate.sample(second * 20L, second * SECOND);
        }
        for (int second = 6; second <= 11; second++) {
            rate.sample(100 + (second - 5) * 10L, second * SECOND);
        }
        assertEquals(10.0, rate.tps().orElseThrow(), 1e-9);
    }

    @Test
    @DisplayName("Un rattrapage ne dépasse pas 20 ; une heure qui recule repart de zéro")
    void bornes() {
        rate.sample(0, 0);
        rate.sample(40, SECOND);
        assertEquals(20.0, rate.tps().orElseThrow(), 1e-9);
        rate.sample(5, 2 * SECOND);
        assertTrue(rate.tps().isEmpty());
        rate.sample(15, 3 * SECOND);
        assertEquals(10.0, rate.tps().orElseThrow(), 1e-9);
    }
}
