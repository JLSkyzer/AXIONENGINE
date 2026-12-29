package dev.axion.diag;

import dev.axion.physics.ImpactReport;

/**
 * Les métriques du solveur d'impacts (C-41, ADR-235), publiées dans l'export de {@code /axion metrics}. Sa durée est celle
 * de l'étape 7 du pas ({@code impacts}), mesurée par le natif.
 */
public final class ImpactMetrics {

    /** Préfixe des métriques du solveur d'impacts. */
    public static final String PREFIX = "axion.impact.";

    /** Les métriques du jeu, dans le registre global. */
    public static final ImpactMetrics GLOBAL = new ImpactMetrics(JavaMetrics.GLOBAL);

    private final JavaMetrics.Metric count;
    private final JavaMetrics.Metric energySum;
    private final JavaMetrics.Metric aggregated;
    private final JavaMetrics.Metric rejected;
    private final JavaMetrics.Metric clipped;
    private final JavaMetrics.Metric deepClamped;
    /** La fraction de joule que le compteur entier n'a pas encore prise. */
    private double remainder;

    /**
     * Déclare les métriques.
     *
     * @param metrics registre où les publier
     */
    public ImpactMetrics(JavaMetrics metrics) {
        count = metrics.counter(PREFIX + "count", "count");
        energySum = metrics.counter(PREFIX + "energy_sum", "J");
        aggregated = metrics.counter(PREFIX + "aggregated", "count");
        rejected = metrics.counter(PREFIX + "rejected", "count");
        clipped = metrics.counter(PREFIX + "clipped", "count");
        deepClamped = metrics.counter(PREFIX + "deep_clamped", "count");
    }

    /**
     * Ajoute ce qu'un tick a résolu.
     *
     * @param section la section des impacts du tick
     */
    public void tick(ImpactReport.Section section) {
        count.add(section.reports().size());
        aggregated.add(section.aggregated());
        rejected.add(section.rejected());
        clipped.add(section.clipped());
        deepClamped.add(section.deepClamped());
        if (Double.isFinite(section.energySum()) && section.energySum() > 0.0) {
            double total = remainder + section.energySum();
            long whole = (long) total;
            energySum.add(whole);
            remainder = total - whole;
        }
    }
}
