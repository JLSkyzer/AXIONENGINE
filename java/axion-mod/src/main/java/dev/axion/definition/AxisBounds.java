package dev.axion.definition;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * Les bornes et le neutre d'un axe de siège (ADR-208 D1), ce que la definition dit et ce qu'elle laisse au moteur :
 * le vérificateur, la variable qui tient la position et la table compilée les lisent ici, une seule fois écrits.
 *
 * <p>Sans {@code min} ni {@code max}, ce sont ceux de la cible : {@code [-1, 1]} pour la direction, {@code [0, 1]}
 * pour les autres entrées ; pour une variable, ses bornes, ramenées dans {@code [-1, 1]}. Sans {@code neutral}, 0,
 * ramené dans les bornes.
 *
 * @param min la borne basse
 * @param max la borne haute
 * @param neutral la position au repos
 */
record AxisBounds(double min, double max, double neutral) {

    /** {@return la plus petite position que l'entrée visée admet (12.8)} */
    static double lowest(Seating.Control target) {
        return target == Seating.Control.STEER ? -1.0 : 0.0;
    }

    /**
     * {@return les bornes et le neutre d'un axe}
     *
     * @param axis sa déclaration
     * @param target l'entrée qu'il mène, {@code null} s'il mène une variable
     * @param variable la variable qu'il mène, {@code null} s'il mène une entrée
     */
    static AxisBounds of(JsonObject axis, Seating.Control target, Variables.Variable variable) {
        double low = target != null ? lowest(target) : Math.max(-1.0, variable.min());
        double high = target != null ? 1.0 : Math.min(1.0, variable.max());
        double min = number(axis, "min", low);
        double max = number(axis, "max", high);
        return new AxisBounds(min, max, number(axis, "neutral", Math.max(min, Math.min(max, 0.0))));
    }

    private static double number(JsonObject object, String key, double absent) {
        return object.get(key) instanceof JsonPrimitive primitive && primitive.isNumber()
                ? primitive.getAsDouble()
                : absent;
    }
}
