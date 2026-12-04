package dev.axion.render;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * Ce que la section {@code render} d'une definition change à son dessin (R-1785, ADR-192).
 *
 * <p>La distance se compose avec celle du joueur par la plus courte des deux : celle-ci se juge ici, l'autre dans le
 * natif. Le biais s'ajoute à celui du joueur et de la dégradation, borné par le natif.
 *
 * @param maxDistance {@code render.max_distance}, en blocs ; {@link Double#POSITIVE_INFINITY} sans
 * @param lodBias {@code render.lod_bias} ; 0 sans
 */
public record DefinitionRender(double maxDistance, int lodBias) {

    /** Une definition qui n'écrit ni distance ni biais. */
    public static final DefinitionRender NONE = new DefinitionRender(Double.POSITIVE_INFINITY, 0);

    /**
     * {@return ce qu'écrit la definition dont voici la racine, jugée par son schéma}
     *
     * @param root racine du document
     */
    public static DefinitionRender of(JsonObject root) {
        if (!(root.get("render") instanceof JsonObject render)) {
            return NONE;
        }
        double distance = render.get("max_distance") instanceof JsonPrimitive written
                ? written.getAsDouble() : Double.POSITIVE_INFINITY;
        int bias = render.get("lod_bias") instanceof JsonPrimitive written ? written.getAsInt() : 0;
        return new DefinitionRender(distance, bias);
    }

    /**
     * {@return si une assembly à cette distance de la caméra ne se dessine pas}
     *
     * @param distanceSquared carré de la distance de la caméra au point le plus proche de sa boîte
     */
    public boolean hides(double distanceSquared) {
        return maxDistance < 0 || distanceSquared > maxDistance * maxDistance;
    }

    /** {@return le biais, dans les bits des drapeaux d'un candidat} */
    public int lodBiasFlags() {
        return RenderPrepCodec.lodBiasFlags(lodBias);
    }
}
