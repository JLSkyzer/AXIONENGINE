package dev.axion.quality;

/**
 * Les leviers du rendu que le gouverneur actionne quand {@code budgets.render_prep_ns} est dépassé (ADR-192 D3),
 * dans l'ordre de dégradation du §19.12, étapes 6 et 8 à 12 ; la remontée les reprend à l'envers. Les étapes 1 à 5 et 7
 * s'insèrent parmi eux avec leurs sous-systèmes (M9).
 */
public enum RenderStep {
    /** Étape 6 : niveau de déformation descendu d'un cran, les résidus d'abord, l'élastique ensuite, jusqu'à Q-1. */
    DEFORMATION,
    /** Étape 8 : biais de LOD +1, puis +2. */
    LOD,
    /** Étape 9 : distance de rendu réduite de 16 blocs en 16, jusqu'à 32. */
    DISTANCE,
    /** Étape 10 : nodes de détail et d'intérieur masqués. */
    DETAILS,
    /** Étape 11 : niveau de skinning descendu jusqu'à Q-1. */
    SKINNING,
    /** Étape 12 : plafond d'instances rendues divisé par deux, jusqu'à 64. */
    INSTANCES
}
