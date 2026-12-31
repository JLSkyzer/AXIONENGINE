package dev.axion.quality;

import dev.axion.diag.Texts;

/**
 * Un cran que le gouverneur a pris ou rendu, avec sa cause (C-77 point 3, R-1880).
 *
 * @param step le levier
 * @param from valeur quittée : niveau de déformation, biais de LOD, distance en blocs, 0 ou 1 pour les nodes montrés ou
 *     masqués, niveau de skinning, plafond d'instances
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
        RENDER_PREP("axion.diag.measure.render_prep", "budgets.render_prep_ns", null),
        /** Les triangles dessinés par image. */
        TRIANGLES("axion.diag.measure.triangles", "budgets.max_triangles_frame", "axion.diag.measure.unit_triangles");

        private final String subject;
        private final String key;
        /** La clé de l'unité ; nulle : des nanosecondes, qui ne se traduisent pas. */
        private final String unit;

        Measure(String subject, String key, String unit) {
            this.subject = subject;
            this.key = key;
            this.unit = unit;
        }
    }

    /** {@return le changement dit en une ligne, cause comprise (R-820)} */
    public String describe() {
        return describe(Texts.FRENCH);
    }

    /**
     * {@return la même ligne, dans la langue demandée}
     *
     * @param texts la langue
     */
    public String describe(Texts texts) {
        return texts.get("axion.diag.change.line", effect(texts), cause(texts));
    }

    /** {@return pourquoi : la mesure face à son budget} */
    public String cause() {
        return cause(Texts.FRENCH);
    }

    /**
     * {@return la même cause, dans la langue demandée}
     *
     * @param texts la langue
     */
    public String cause(Texts texts) {
        return texts.get(degrades ? "axion.diag.change.over" : "axion.diag.change.calm", texts.get(measure.subject), p95,
                measure.unit == null ? "ns" : texts.get(measure.unit), measure.key, budget)
                + (budget == 0 ? texts.get("axion.diag.change.unlimited") : "");
    }

    private String effect(Texts texts) {
        return switch (step) {
            case DEFORMATION -> texts.get("axion.diag.change.deformation", level(from), level(to));
            case LOD -> texts.get("axion.diag.change.lod", from, to);
            case DISTANCE -> texts.get("axion.diag.change.distance", from, to);
            case DETAILS -> texts.get(to == 1 ? "axion.diag.change.details_hidden" : "axion.diag.change.details_shown");
            case SKINNING -> texts.get("axion.diag.change.skinning", level(from), level(to));
            case INSTANCES -> texts.get("axion.diag.change.instances", from, to);
        };
    }

    private static String level(long value) {
        return QualityLevel.values()[(int) value].describe();
    }
}
