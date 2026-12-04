package dev.axion.quality;

/**
 * Un cran que le gouverneur a pris ou rendu, avec sa cause (C-77 point 3, R-1880).
 *
 * @param step le levier
 * @param from valeur quittée : biais de LOD, distance en blocs, 0 ou 1 pour les nodes montrés ou masqués, niveau
 *     de skinning, plafond d'instances
 * @param to valeur atteinte, dans la même unité
 * @param degrades vrai si le cran dégrade
 * @param measure ce dont la mesure a décidé
 * @param p95 p95 de cette mesure, dans son unité
 * @param budget son budget, dans la même unité ; nul : sans limite
 */
public record QualityChange(
        RenderStep step, long from, long to, boolean degrades, Measure measure, long p95, long budget) {

    /** Ce que le gouverneur du client mesure, contre le budget qui le borne. */
    public enum Measure {
        /** La préparation de rendu d'une image. */
        RENDER_PREP("préparation de rendu", "budgets.render_prep_ns", "ns"),
        /** Les triangles dessinés par image. */
        TRIANGLES("triangles par image", "budgets.max_triangles_frame", "triangles");

        private final String subject;
        private final String key;
        private final String unit;

        Measure(String subject, String key, String unit) {
            this.subject = subject;
            this.key = key;
            this.unit = unit;
        }
    }

    /** {@return le changement dit en une ligne, cause comprise (R-820)} */
    public String describe() {
        return effect() + " : " + cause();
    }

    /** {@return pourquoi : la mesure face à son budget} */
    public String cause() {
        return measure.subject + (degrades ? " au-dessus du budget" : " au calme") + ", p95 " + p95 + " " + measure.unit
                + ", " + measure.key + " = " + budget + (budget == 0 ? " (sans limite)" : "");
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
