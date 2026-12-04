package dev.axion.quality;

import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * La surveillance d'un budget côté client (C-77, 25.5, 25.6), de durée ou de compte : logique pure, horloge injectée.
 *
 * <p>Elle décide sur le p95 de fenêtres de {@value #WINDOW_FRAMES} frames, jamais sur un pic (R-1870) :
 * descendre quand le p95 dépasse le budget trois fenêtres de suite ; remonter quand il reste sous 60 % du
 * budget depuis 30 s ; au plus un changement toutes les 10 s. Une fenêtre entre les deux interrompt les deux
 * séries. Un budget nul ne limite rien : toute fenêtre est calme.
 *
 * <p>La surveillance propose, l'appelant dispose : elle ne compte un changement que si {@link #changed} le
 * lui dit ; un niveau déjà au plancher ou forcé ne démarre donc aucun espacement.
 *
 * <p>Fil de rendu seul.
 */
public final class BudgetWatch {

    /** Frames d'une fenêtre de mesure (25.5). */
    public static final int WINDOW_FRAMES = 100;

    /** Fenêtres consécutives au-dessus du budget avant une descente. */
    private static final int OVER_WINDOWS = 3;
    /** Durée de calme avant une remontée (25.6). */
    private static final long CALM_NANOS = TimeUnit.SECONDS.toNanos(30);
    /** Écart minimal entre deux changements (C-77). */
    private static final long SPACING_NANOS = TimeUnit.SECONDS.toNanos(10);
    /** Seuil de calme, en pourcentage du budget. */
    private static final long CALM_PERCENT = 60;

    /** Ce que la surveillance propose. */
    public enum Verdict {
        LOWER,
        RAISE
    }

    /**
     * Une proposition et sa cause.
     *
     * @param verdict descendre ou remonter
     * @param p95Nanos p95 de la fenêtre qui décide
     * @param budgetNanos le budget ; nul : sans limite
     */
    public record Decision(Verdict verdict, long p95Nanos, long budgetNanos) {}

    private final long budgetNanos;
    private final long[] window = new long[WINDOW_FRAMES];
    private int filled;
    /** Instant de la première mesure de la fenêtre en cours. */
    private long windowStart;
    private int overWindows;
    private boolean calm;
    private long calmSince;
    private boolean moved;
    private long lastChange;

    /**
     * @param budgetNanos le budget de durée surveillé ; nul ou négatif : sans limite
     */
    public BudgetWatch(long budgetNanos) {
        this.budgetNanos = Math.max(0, budgetNanos);
    }

    /** {@return le budget surveillé} */
    public long budgetNanos() {
        return budgetNanos;
    }

    /**
     * Prend en compte la durée d'une frame.
     *
     * @param nanos durée mesurée
     * @param nowNanos horloge monotone
     * @return une proposition, à la frame qui ferme une fenêtre et quand les conditions sont réunies
     */
    public Optional<Decision> observe(long nanos, long nowNanos) {
        if (filled == 0) {
            windowStart = nowNanos;
        }
        window[filled++] = nanos;
        if (filled < WINDOW_FRAMES) {
            return Optional.empty();
        }
        filled = 0;
        Arrays.sort(window);
        // Le rang le plus proche, comme la machine de la simulation.
        long p95 = window[(WINDOW_FRAMES * 95 + 99) / 100 - 1];
        boolean spaced = !moved || nowNanos - lastChange >= SPACING_NANOS;
        if (budgetNanos > 0 && p95 > budgetNanos) {
            calm = false;
            overWindows++;
            return overWindows >= OVER_WINDOWS && spaced
                    ? Optional.of(new Decision(Verdict.LOWER, p95, budgetNanos))
                    : Optional.empty();
        }
        overWindows = 0;
        if (budgetNanos > 0 && p95 * 100 >= budgetNanos * CALM_PERCENT) {
            calm = false;
            return Optional.empty();
        }
        if (!calm) {
            calm = true;
            calmSince = windowStart;
        }
        return nowNanos - calmSince >= CALM_NANOS && spaced
                ? Optional.of(new Decision(Verdict.RAISE, p95, budgetNanos))
                : Optional.empty();
    }

    /**
     * {@return vrai si les fenêtres closes sont au calme depuis assez longtemps pour une remontée}
     *
     * @param nowNanos horloge monotone
     */
    public boolean calm(long nowNanos) {
        return calm && nowNanos - calmSince >= CALM_NANOS;
    }

    /**
     * Un changement proposé a été appliqué : le suivant attendra.
     *
     * @param nowNanos horloge monotone
     */
    public void changed(long nowNanos) {
        moved = true;
        lastChange = nowNanos;
        overWindows = 0;
    }
}
