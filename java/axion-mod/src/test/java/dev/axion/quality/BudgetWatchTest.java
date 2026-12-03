package dev.axion.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** La fenêtre, le p95 et l'hystérésis d'un budget de durée (C-77, 25.5). */
class BudgetWatchTest {

    private static final long BUDGET = 2_000_000;
    private static final long OVER = 3_000_000;
    private static final long CALM = 200_000;
    /** Entre 60 % et 100 % du budget : ni dépassement ni calme. */
    private static final long NEUTRAL = 1_600_000;

    private final Frames frames = new Frames();
    private final BudgetWatch watch = new BudgetWatch(BUDGET);

    /** Une fenêtre, et les décisions qu'elle rend ; chacune appliquée si {@code apply}. */
    private List<BudgetWatch.Decision> window(long nanos, boolean apply) {
        List<BudgetWatch.Decision> decisions = new ArrayList<>();
        frames.window(nanos, (sample, now) -> watch.observe(sample, now).ifPresent(decision -> {
            decisions.add(decision);
            if (apply) {
                watch.changed(now);
            }
        }));
        return decisions;
    }

    @Test
    @DisplayName("T-980 : trois fenêtres au-dessus du budget font descendre, pas deux")
    void troisFenetresAuDessus() {
        assertTrue(window(OVER, true).isEmpty());
        assertTrue(window(OVER, true).isEmpty());
        List<BudgetWatch.Decision> third = window(OVER, true);
        assertEquals(List.of(new BudgetWatch.Decision(BudgetWatch.Verdict.LOWER, OVER, BUDGET)), third);
    }

    @Test
    void auPlusUnChangementToutesLesDixSecondes() {
        window(OVER, true);
        window(OVER, true);
        window(OVER, true);
        long changed = frames.now();
        int windows = 0;
        List<BudgetWatch.Decision> next = List.of();
        while (next.isEmpty()) {
            next = window(OVER, true);
            windows++;
        }
        // Trois fenêtres ne suffisent pas (4,8 s) : la septième est la première à finir dix secondes plus tard.
        assertEquals(7, windows);
        assertTrue(frames.now() - changed >= TimeUnit.SECONDS.toNanos(10));
    }

    @Test
    @DisplayName("T-981 : la remontée attend trente secondes de calme, puis dix entre deux crans")
    void remonteeAvecHysteresis() {
        long started = frames.now();
        List<BudgetWatch.Decision> decisions = List.of();
        while (decisions.isEmpty()) {
            decisions = window(CALM, true);
        }
        assertEquals(BudgetWatch.Verdict.RAISE, decisions.get(0).verdict());
        long first = frames.now();
        assertTrue(first - started >= TimeUnit.SECONDS.toNanos(30));
        assertTrue(first - started < TimeUnit.SECONDS.toNanos(32));
        decisions = List.of();
        while (decisions.isEmpty()) {
            decisions = window(CALM, true);
        }
        assertTrue(frames.now() - first >= TimeUnit.SECONDS.toNanos(10));
        assertTrue(frames.now() - first < TimeUnit.SECONDS.toNanos(12));
    }

    @Test
    @DisplayName("T-981 : une fenêtre qui n'est plus calme repart de zéro")
    void leCalmeSInterrompt() {
        for (int rank = 0; rank < 18; rank++) {
            assertTrue(window(CALM, true).isEmpty());
        }
        assertTrue(window(NEUTRAL, true).isEmpty());
        for (int rank = 0; rank < 18; rank++) {
            assertTrue(window(CALM, true).isEmpty(), "fenêtre " + rank);
        }
    }

    @Test
    void unRefusDAppliquerNeDemarrePasLEspacement() {
        window(OVER, false);
        window(OVER, false);
        assertEquals(1, window(OVER, false).size());
        // Rien n'a changé : la fenêtre suivante, toujours au-dessus, le redemande aussitôt.
        assertEquals(1, window(OVER, false).size());
    }

    @Test
    void laDecisionPorteSurLeP95() {
        List<BudgetWatch.Decision> decisions = new ArrayList<>();
        for (int rank = 0; rank < 3; rank++) {
            int[] frame = {0};
            // Cinq pics sur cent : le p95 reste la base.
            frames.window(CALM, (sample, now) ->
                    watch.observe(frame[0]++ % 20 == 19 ? OVER : sample, now).ifPresent(decisions::add));
        }
        assertTrue(decisions.isEmpty());
    }

    @Test
    void unBudgetNulNeLimitePas() {
        BudgetWatch free = new BudgetWatch(0);
        List<BudgetWatch.Decision> decisions = new ArrayList<>();
        for (int rank = 0; rank < 25; rank++) {
            frames.window(OVER, (sample, now) -> free.observe(sample, now).ifPresent(decisions::add));
        }
        assertTrue(!decisions.isEmpty());
        assertTrue(decisions.stream().allMatch(d -> d.verdict() == BudgetWatch.Verdict.RAISE));
    }
}
