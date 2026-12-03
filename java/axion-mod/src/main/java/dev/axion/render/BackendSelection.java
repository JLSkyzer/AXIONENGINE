package dev.axion.render;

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
     * @param reason pourquoi, tel que le journal l'affichera (R-1493 : entrée unique au
     *     démarrage du backend)
     */
    public record Selection(Kind kind, String reason) {}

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
            return new Selection(Kind.VANILLA, "shaderpack en usage : backend vanilla obligatoire");
        }
        if ("vanilla".equals(requested)) {
            return new Selection(Kind.VANILLA, "render.backend = vanilla");
        }
        String asked = "native".equals(requested) ? "native" : "auto";
        if (vanillaLighting && "auto".equals(asked)) {
            return new Selection(Kind.VANILLA, "éclairage forcé à Q-0 : backend vanilla");
        }
        if (nativeAvailable) {
            return new Selection(Kind.NATIVE, "render.backend = " + asked);
        }
        return new Selection(
                Kind.VANILLA, "render.backend = " + asked + ", backend natif indisponible : repli vanilla");
    }
}
