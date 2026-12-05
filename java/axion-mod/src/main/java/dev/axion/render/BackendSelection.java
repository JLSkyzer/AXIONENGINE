package dev.axion.render;

import dev.axion.diag.Texts;

/**
 * Choix du backend de rendu (R-1490, ADR-118) — logique pure, sans Forge.
 *
 * <p>Deux backends (§19.2) : {@link Kind#NATIVE} (pipeline OpenGL dédié, C-60) et
 * {@link Kind#VANILLA} (rendu à travers Minecraft, C-61). Le backend vanilla est le repli
 * universel (R-1491) et il est <b>obligatoire</b> sous shaderpack (fiche 5.48) : un
 * shaderpack écrit son propre G-buffer, que le backend natif ne peut pas alimenter (§19.1). Un
 * mod de shaders installé, pack coupé, ne l'impose pas (ADR-129) : {@link ShaderpackProbe} le dit.
 */
public final class BackendSelection {

    /** Backend effectivement retenu. */
    public enum Kind {
        /** Pipeline OpenGL dédié (C-60). */
        NATIVE,
        /** Rendu à travers {@code RenderType}/{@code VertexConsumer} de Minecraft (C-61). */
        VANILLA
    }

    /**
     * Résultat d'un choix.
     *
     * @param kind backend retenu
     * @param why la clé de la raison
     * @param requested la valeur de {@code render.backend} que la raison cite
     */
    public record Selection(Kind kind, String why, String requested) {

        /** {@return pourquoi, tel que le journal l'affichera (R-1493 : entrée unique au démarrage du backend)} */
        public String reason() {
            return reason(Texts.FRENCH);
        }

        /**
         * {@return la même raison, dans la langue demandée}
         *
         * @param texts la langue
         */
        public String reason(Texts texts) {
            return texts.get(why, requested);
        }
    }

    private BackendSelection() {}

    /**
     * Choisit le backend.
     *
     * @param requested valeur de {@code render.backend} : {@code auto}, {@code native} ou
     *     {@code vanilla} ; toute autre valeur est traitée comme {@code auto}
     * @param nativeAvailable vrai si le backend natif est livré et initialisable
     * @param shaderpackActive vrai si un shaderpack est en usage ({@link ShaderpackProbe#inUse()})
     * @return le backend retenu et sa raison
     */
    public static Selection select(String requested, boolean nativeAvailable, boolean shaderpackActive) {
        return select(requested, nativeAvailable, shaderpackActive, false);
    }

    /**
     * Choisit le backend, l'éclairage forcé compris (ADR-192 D1) : Q-0 demande le backend vanilla quand
     * {@code render.backend} ne nomme rien.
     *
     * @param requested valeur de {@code render.backend}
     * @param nativeAvailable vrai si le backend natif est livré et initialisable
     * @param shaderpackActive vrai si un shaderpack est en usage
     * @param vanillaLighting vrai si {@code lighting} est forcé à Q-0
     * @return le backend retenu et sa raison
     */
    public static Selection select(
            String requested, boolean nativeAvailable, boolean shaderpackActive, boolean vanillaLighting) {
        if (shaderpackActive) {
            return new Selection(Kind.VANILLA, "axion.diag.backend.shaderpack", "");
        }
        if ("vanilla".equals(requested)) {
            return new Selection(Kind.VANILLA, "axion.diag.backend.requested", "vanilla");
        }
        String asked = "native".equals(requested) ? "native" : "auto";
        if (vanillaLighting && "auto".equals(asked)) {
            return new Selection(Kind.VANILLA, "axion.diag.backend.lighting_off", asked);
        }
        if (nativeAvailable) {
            return new Selection(Kind.NATIVE, "axion.diag.backend.requested", asked);
        }
        return new Selection(Kind.VANILLA, "axion.diag.backend.unavailable", asked);
    }
}
