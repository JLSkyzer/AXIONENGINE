package dev.axion.physics;

import dev.axion.diag.JavaMetrics;

/**
 * Le budget des rayons d'un côté (ADR-193 D3, R-1775) : le temps qu'ils ont pris dans le tick courant. Épuisé, les
 * suivants ne testent que les boîtes englobantes. Logique pure.
 */
public final class QueryBudget {

    private final JavaMetrics.Budget metric;
    private long tick = Long.MIN_VALUE;
    private long spent;
    private boolean counted;

    /** @param metric la consommation et les dépassements du budget */
    public QueryBudget(JavaMetrics.Budget metric) {
        this.metric = metric;
    }

    /**
     * {@return vrai si les rayons de ce tick ont pris leur budget}
     *
     * @param now le tick courant
     * @param limit le budget, en nanosecondes ; {@code 0} ou moins, sans limite
     */
    public synchronized boolean exhausted(long now, long limit) {
        enter(now);
        return limit > 0 && spent >= limit;
    }

    /**
     * Compte le temps d'un rayon ; un tick qui atteint le budget compte un dépassement.
     *
     * @param now le tick courant
     * @param nanos le temps pris
     * @param limit le budget, en nanosecondes ; {@code 0} ou moins, sans limite
     */
    public synchronized void spend(long now, long nanos, long limit) {
        enter(now);
        long total = spent + Math.max(0, nanos);
        spent = total < 0 ? Long.MAX_VALUE : total;
        metric.consumed().set(spent);
        if (limit > 0 && spent >= limit && !counted) {
            metric.overruns().increment();
            counted = true;
        }
    }

    /** Oublie le temps déjà pris. */
    public synchronized void forget() {
        tick = Long.MIN_VALUE;
    }

    private void enter(long now) {
        if (now != tick) {
            tick = now;
            spent = 0;
            counted = false;
        }
    }
}
