package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.diag.JavaMetrics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-193 D3, R-1775 : le budget des rayons d'un tick, et le mode approché quand il est épuisé. */
class QueryBudgetTest {

    private final JavaMetrics.Budget metric = new JavaMetrics().budget("budgets.query_ns_per_tick", "ns");
    private final QueryBudget budget = new QueryBudget(metric);

    @Test
    @DisplayName("Épuisé quand les rayons du tick ont pris leur budget, et de nouveau neuf au tick suivant")
    void parTick() {
        assertFalse(budget.exhausted(7, 1_000));
        budget.spend(7, 600, 1_000);
        assertFalse(budget.exhausted(7, 1_000));
        budget.spend(7, 400, 1_000);
        assertTrue(budget.exhausted(7, 1_000));
        assertFalse(budget.exhausted(8, 1_000));
    }

    @Test
    @DisplayName("La métrique dit le temps du tick, et un dépassement par tick qui dépasse")
    void metriques() {
        budget.spend(1, 900, 1_000);
        assertEquals(900, metric.consumed().value());
        assertEquals(0, metric.overruns().value());
        budget.spend(1, 900, 1_000);
        budget.spend(1, 900, 1_000);
        assertEquals(2_700, metric.consumed().value());
        assertEquals(1, metric.overruns().value());
        budget.spend(2, 1_500, 1_000);
        assertEquals(1_500, metric.consumed().value());
        assertEquals(2, metric.overruns().value());
    }

    @Test
    @DisplayName("R-300 : un budget nul veut dire sans limite")
    void sansLimite() {
        budget.spend(3, Long.MAX_VALUE, 0);
        budget.spend(3, Long.MAX_VALUE, 0);
        assertFalse(budget.exhausted(3, 0));
        assertEquals(0, metric.overruns().value());
        assertEquals(Long.MAX_VALUE, metric.consumed().value());
    }

    @Test
    @DisplayName("Oublié, le tick repart de zéro")
    void oublie() {
        budget.spend(4, 5_000, 1_000);
        budget.forget();
        assertFalse(budget.exhausted(4, 1_000));
    }
}
