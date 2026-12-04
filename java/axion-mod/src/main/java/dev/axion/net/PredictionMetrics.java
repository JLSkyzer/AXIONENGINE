package dev.axion.net;

import dev.axion.diag.JavaMetrics;

/**
 * Ce que la prédiction fait et le temps qu'elle prend (R-500, CAP-53), lus avec les autres métriques par
 * {@code /axion metrics export client}. Les durées sont celles du fil principal du client : un pas neuf, ou une
 * correction entière, rejeu compris. Logique pure, sans Forge.
 */
public final class PredictionMetrics {

    private final JavaMetrics.Metric steps;
    private final JavaMetrics.Metric stepNanos;
    private final JavaMetrics.Metric corrections;
    private final JavaMetrics.Metric reconcileNanos;
    private final JavaMetrics.Metric replayedSteps;
    private final JavaMetrics.Metric accepted;

    /**
     * @param metrics le registre qui les porte
     */
    public PredictionMetrics(JavaMetrics metrics) {
        steps = metrics.counter("axion.prediction.steps", "count");
        stepNanos = metrics.counter("axion.prediction.step_ns", "ns");
        corrections = metrics.counter("axion.prediction.corrections", "count");
        reconcileNanos = metrics.counter("axion.prediction.reconcile_ns", "ns");
        replayedSteps = metrics.counter("axion.prediction.replayed_steps", "count");
        accepted = metrics.counter("axion.prediction.accepted", "count");
    }

    /**
     * Un pas neuf vient d'être prédit.
     *
     * @param nanos sa durée
     */
    public void advanced(long nanos) {
        steps.increment();
        stepNanos.add(nanos);
    }

    /**
     * Une correction vient d'être traitée ; une périmée, ignorée, ne compte pas.
     *
     * @param done son bilan
     */
    public void reconciled(Prediction.Reconciliation done) {
        if (done.outcome() == Prediction.Outcome.STALE) {
            return;
        }
        corrections.increment();
        reconcileNanos.add(done.nanos());
        replayedSteps.add(done.replayed());
        if (done.outcome() == Prediction.Outcome.ACCEPTED) {
            accepted.increment();
        }
    }
}
