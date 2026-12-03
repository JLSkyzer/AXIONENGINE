package dev.axion.quality;

/**
 * Un changement de niveau décidé par le gouverneur, avec sa cause (C-77 point 3, R-1880).
 *
 * @param subsystem le sous-système
 * @param from niveau quitté
 * @param to niveau atteint
 * @param p95Nanos p95 de la préparation de rendu qui a décidé
 * @param budgetNanos {@code budgets.render_prep_ns} ; nul : sans limite
 */
public record QualityChange(
        QualitySubsystem subsystem, QualityLevel from, QualityLevel to, long p95Nanos, long budgetNanos) {

    /** {@return vrai si le changement dégrade} */
    public boolean degrades() {
        return to.value() < from.value();
    }

    /** {@return le changement dit en une ligne, cause comprise (R-820)} */
    public String describe() {
        String budget = "budgets.render_prep_ns = " + budgetNanos + (budgetNanos == 0 ? " (sans limite)" : "");
        return "qualité " + subsystem.token() + " " + from.describe() + " → " + to.describe() + " : "
                + (degrades() ? "préparation de rendu au-dessus du budget" : "préparation de rendu au calme")
                + ", p95 " + p95Nanos + " ns, " + budget;
    }
}
