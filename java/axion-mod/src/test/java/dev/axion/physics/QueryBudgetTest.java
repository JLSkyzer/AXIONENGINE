package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.diag.JavaMetrics;
import java.util.Map;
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
    @DisplayName("ADR-193, Propriété : le temps de chaque mod, ses rayons approchés et les dépassements qu'il a causés")
    void parMod() {
        budget.spend(1, 600, 1_000, "radar", false);
        budget.spend(1, 600, 1_000, "phare", false);
        budget.spend(1, 10, 1_000, "radar", true);
        assertEquals(Map.of("radar", new QueryBudget.Usage(2, 610, 1, 0), "phare", new QueryBudget.Usage(1, 600, 0, 1)),
                budget.usage());
        assertEquals(1_210, budget.spent(1));
        assertEquals(0, budget.spent(2), "un autre tick n'a encore rien pris");

        budget.spend(2, 1_500, 1_000, "radar", false);
        assertEquals(new QueryBudget.Usage(3, 2_110, 1, 1), budget.usage().get("radar"), "cumulé d'un tick à l'autre");
        budget.forget();
        assertEquals(2, budget.usage().size(), "oublier le tick garde les comptes");
    }

    @Test
    @DisplayName("Un temps négatif compte zéro, et les cumuls ne débordent pas")
    void bornes() {
        budget.spend(1, 100, 0, "radar", false);
        budget.spend(1, -5, 0, "radar", false);
        assertEquals(100, budget.usage().get("radar").nanos(), "un temps négatif ne retire rien");
        assertEquals(100, budget.spent(1));
        budget.spend(1, Long.MAX_VALUE, 0, "radar", false);
        budget.spend(1, Long.MAX_VALUE, 0, "radar", false);
        assertEquals(new QueryBudget.Usage(4, Long.MAX_VALUE, 0, 0), budget.usage().get("radar"));
        budget.spend(1, 1, 0);
        assertEquals(1, budget.usage().size(), "sans appelant, rien n'est attribué");
    }

    @Test
    @DisplayName("Oublié, le tick repart de zéro")
    void oublie() {
        budget.spend(4, 5_000, 1_000);
        budget.forget();
        assertFalse(budget.exhausted(4, 1_000));
    }
}
