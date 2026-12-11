package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** R-500, CAP-14 : le portage dit le temps qu'il prend au client. */
class CarryMetricsTest {

    private final JavaMetrics metriques = new JavaMetrics();
    private final CarryMetrics portage = new CarryMetrics(metriques);

    private long valeur(String nom) {
        return metriques.counter(nom, "ns").value();
    }

    @Test
    @DisplayName("Le tick, l'image et la collision du portage se comptent à part")
    void troisDurees() {
        portage.ticked(1_000);
        portage.ticked(500);
        portage.framed(300);
        portage.collided(70);
        assertEquals(1_500, valeur("axion.carry.client_tick_ns"));
        assertEquals(300, valeur("axion.carry.client_frame_ns"));
        assertEquals(70, valeur("axion.carry.client_collide_ns"));
        assertEquals(1_870, portage.totalNanos());
        assertEquals(300, portage.frameNanos());
        assertEquals(70, portage.collideNanos());
    }
}
