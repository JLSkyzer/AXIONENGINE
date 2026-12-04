package dev.axion.quality;

/**
 * Un cran que le gouverneur a pris ou rendu, avec sa cause (C-77 point 3, R-1880).
 *
 * @param step le levier
 * @param from valeur quittée : biais de LOD, distance en blocs, 0 ou 1 pour les nodes montrés ou masqués, niveau
 *     de skinning, plafond d'instances
 * @param to valeur atteinte, dans la même unité
 * @param degrades vrai si le cran dégrade
 * @param p95Nanos p95 de la préparation de rendu qui a décidé
 * @param budgetNanos {@code budgets.render_prep_ns} ; nul : sans limite
 */
public record QualityChange(
        RenderStep step, long from, long to, boolean degrades, long p95Nanos, long budgetNanos) {

    /** {@return le changement dit en une ligne, cause comprise (R-820)} */
    public String describe() {
        return effect() + " : " + cause();
    }

    /** {@return pourquoi : la préparation de rendu mesurée face à son budget} */
    public String cause() {
        String budget = "budgets.render_prep_ns = " + budgetNanos + (budgetNanos == 0 ? " (sans limite)" : "");
        return (degrades ? "préparation de rendu au-dessus du budget" : "préparation de rendu au calme")
                + ", p95 " + p95Nanos + " ns, " + budget;
    }

    private String effect() {
        return switch (step) {
            case LOD -> "qualité rendu, biais de LOD +" + from + " → +" + to;
            case DISTANCE -> "qualité rendu, distance " + from + " → " + to + " blocs";
            case DETAILS -> "qualité rendu, nodes de détail et d'intérieur " + (to == 1 ? "masqués" : "montrés");
            case SKINNING -> "qualité " + QualitySubsystem.SKINNING.token() + " " + level(from) + " → " + level(to);
            case INSTANCES -> "qualité rendu, plafond d'instances " + from + " → " + to;
        };
    }

    private static String level(long value) {
        return QualityLevel.values()[(int) value].describe();
    }
}
