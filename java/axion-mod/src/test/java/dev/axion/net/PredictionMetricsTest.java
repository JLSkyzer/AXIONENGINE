package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.axion.diag.JavaMetrics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** R-500, CAP-53 : la prédiction dit ce qu'elle fait et le temps qu'elle prend. */
class PredictionMetricsTest {

    private final JavaMetrics metriques = new JavaMetrics();
    private final PredictionMetrics prediction = new PredictionMetrics(metriques);

    private long valeur(String nom) {
        return metriques.counter(nom, nom.endsWith("_ns") ? "ns" : "count").value();
    }

    @Test
    @DisplayName("Un pas neuf compte, avec sa durée")
    void pasNeuf() {
        prediction.advanced(120_000);
        prediction.advanced(80_000);
        assertEquals(2, valeur("axion.prediction.steps"));
        assertEquals(200_000, valeur("axion.prediction.step_ns"));
    }

    @Test
    @DisplayName("Une correction compte sa durée et ses pas rejoués ; acceptée sans rejeu, elle se compte à part")
    void corrections() {
        prediction.reconciled(new Prediction.Reconciliation(Prediction.Outcome.MATCH, 0, 5_000));
        prediction.reconciled(new Prediction.Reconciliation(Prediction.Outcome.REPLAYED, 6, 900_000));
        prediction.reconciled(new Prediction.Reconciliation(Prediction.Outcome.ACCEPTED, 0, 8_300_000));
        assertEquals(3, valeur("axion.prediction.corrections"));
        assertEquals(9_205_000, valeur("axion.prediction.reconcile_ns"));
        assertEquals(6, valeur("axion.prediction.replayed_steps"));
        assertEquals(1, valeur("axion.prediction.accepted"));
    }

    @Test
    @DisplayName("Une correction périmée, ignorée, ne compte pas")
    void perimee() {
        prediction.reconciled(new Prediction.Reconciliation(Prediction.Outcome.STALE, 0, 0));
        assertEquals(0, valeur("axion.prediction.corrections"));
    }
}
