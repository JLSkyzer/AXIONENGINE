package dev.axion.debug;

/**
 * Les drapeaux et les couleurs des plages de la déformation (ADR-249, miroir de {@code deform_flags} du natif). Logique pure.
 */
public final class DeformColors {

    /** Niveau de 0 (intact) à 7. */
    public static final int LEVEL_MASK = 7;

    /** Croix des nœuds ancrés ({@code deform_lattice}). */
    public static final int ANCHORED = 1 << 3;

    /** Arêtes d'une cellule déchirée ({@code strain}). */
    public static final int TORN = 1 << 4;

    /** Traits du repos à la position déformée ({@code deform_lattice}). */
    public static final int MOVED = 1 << 5;

    private static final int REGION_SHIFT = 8;

    /** La grille déformée de {@code deform_lattice}. */
    public static final int LATTICE = 0x8090A0;

    /** Les nœuds ancrés. */
    public static final int ANCHOR = 0xFF40FF;

    /** Les traits de déplacement. */
    public static final int DISPLACEMENT = 0xFFFFFF;

    /** Les arêtes déchirées. */
    public static final int TORN_COLOR = 0xFF00FF;

    /** Du bleu (niveau 0) au rouge (niveau 7). */
    private static final int[] SCALE = {
        0x2040FF, 0x2090FF, 0x20D0E0, 0x40E060, 0xC0E020, 0xFFC000, 0xFF7000, 0xFF1010,
    };

    private DeformColors() {}

    /** {@return le rang de la région d'une plage de la déformation} */
    public static int region(int flags) {
        return flags >>> REGION_SHIFT & 0xFFFF;
    }

    /** {@return la couleur d'un niveau} */
    public static int level(int flags) {
        return SCALE[flags & LEVEL_MASK];
    }

    /** {@return la couleur d'une plage de {@code deform_lattice}} */
    public static int lattice(int flags) {
        if ((flags & ANCHORED) != 0) {
            return ANCHOR;
        }
        return (flags & MOVED) != 0 ? DISPLACEMENT : LATTICE;
    }

    /** {@return la couleur d'une plage de {@code strain}} */
    public static int strain(int flags) {
        return (flags & TORN) != 0 ? TORN_COLOR : level(flags);
    }
}
