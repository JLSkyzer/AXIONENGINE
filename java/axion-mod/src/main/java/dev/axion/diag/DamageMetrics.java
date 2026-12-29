package dev.axion.diag;

import dev.axion.physics.PartDamageReport;

/**
 * Les métriques de l'étape de dommage (C-35, ADR-236 D7), publiées dans l'export de {@code /axion metrics}. Sa durée est celle
 * de l'étape 8 du pas ({@code damage}), mesurée par le natif.
 */
public final class DamageMetrics {

    /** Préfixe des métriques du dommage. */
    public static final String PREFIX = "axion.damage.";

    /** Les métriques du jeu, dans le registre global. */
    public static final DamageMetrics GLOBAL = new DamageMetrics(JavaMetrics.GLOBAL);

    private final JavaMetrics.Metric processed;
    private final JavaMetrics.Metric deferred;
    private final JavaMetrics.Metric forcedMerges;
    private final JavaMetrics.Metric propagated;
    private final JavaMetrics.Metric roundingRejected;
    private final JavaMetrics.Metric noRegion;
    private final JavaMetrics.Metric stageChanges;

    /**
     * Déclare les métriques.
     *
     * @param metrics registre où les publier
     */
    public DamageMetrics(JavaMetrics metrics) {
        processed = metrics.counter(PREFIX + "processed", "count");
        deferred = metrics.counter(PREFIX + "deferred", "count");
        forcedMerges = metrics.counter(PREFIX + "forced_merges", "count");
        propagated = metrics.counter(PREFIX + "propagated", "count");
        roundingRejected = metrics.counter(PREFIX + "rounding_rejected", "count");
        noRegion = metrics.counter(PREFIX + "no_region", "count");
        stageChanges = metrics.counter(PREFIX + "stage_changes", "count");
    }

    /**
     * Ajoute ce qu'un tick a résolu.
     *
     * @param section la section du dommage du tick
     */
    public void tick(PartDamageReport.Section section) {
        processed.add(section.processed());
        deferred.add(section.deferred());
        forcedMerges.add(section.forcedMerges());
        propagated.add(section.propagated());
        roundingRejected.add(section.roundingRejected());
        noRegion.add(section.noRegion());
        stageChanges.add(section.reports().stream().filter(report -> report.from() != report.to()).count());
    }
}
