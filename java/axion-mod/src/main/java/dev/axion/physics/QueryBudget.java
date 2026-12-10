package dev.axion.physics;

import dev.axion.diag.JavaMetrics;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * Le budget des rayons d'un côté (ADR-193 D3, R-1775) : le temps qu'ils ont pris dans le tick courant. Épuisé, les
 * suivants ne testent que les boîtes englobantes. Il compte aussi, depuis le lancement du jeu, ce que chaque mod en a
 * pris. Logique pure.
 */
public final class QueryBudget {

    private final JavaMetrics.Budget metric;
    private long tick = Long.MIN_VALUE;
    private long spent;
    private boolean counted;
    private final Map<String, Usage> usage = new TreeMap<>();

    /**
     * Ce qu'un mod a pris du budget depuis le lancement du jeu.
     *
     * @param rays ses rayons
     * @param nanos leur temps
     * @param approximate ceux qui n'ont testé que les boîtes, le budget du tick épuisé
     * @param overruns les ticks dont son rayon a atteint le budget
     */
    public record Usage(long rays, long nanos, long approximate, long overruns) {}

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
        charge(now, nanos, limit);
    }

    /**
     * Compte le temps d'un rayon et l'attribue.
     *
     * @param now le tick courant
     * @param nanos le temps pris
     * @param limit le budget, en nanosecondes ; {@code 0} ou moins, sans limite
     * @param caller le mod qui l'a lancé, vide s'il n'est d'aucun mod
     * @param approximate vrai s'il n'a testé que les boîtes
     */
    public synchronized void spend(long now, long nanos, long limit, String caller, boolean approximate) {
        boolean overran = charge(now, nanos, limit);
        Usage before = usage.getOrDefault(caller, new Usage(0, 0, 0, 0));
        usage.put(caller, new Usage(before.rays() + 1, sum(before.nanos(), nanos),
                before.approximate() + (approximate ? 1 : 0), before.overruns() + (overran ? 1 : 0)));
    }

    /**
     * {@return le temps pris par les rayons de ce tick}
     *
     * @param now le tick courant
     */
    public synchronized long spent(long now) {
        enter(now);
        return spent;
    }

    /** {@return ce que chaque mod a pris depuis le lancement du jeu, rangé par identifiant} */
    public synchronized Map<String, Usage> usage() {
        return Collections.unmodifiableMap(new TreeMap<>(usage));
    }

    /** {@return vrai si ce temps fait atteindre le budget du tick pour la première fois} */
    private boolean charge(long now, long nanos, long limit) {
        enter(now);
        spent = sum(spent, nanos);
        metric.consumed().set(spent);
        if (limit > 0 && spent >= limit && !counted) {
            metric.overruns().increment();
            counted = true;
            return true;
        }
        return false;
    }

    private static long sum(long total, long nanos) {
        long next = total + Math.max(0, nanos);
        return next < 0 ? Long.MAX_VALUE : next;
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
