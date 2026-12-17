package dev.axion.world;

/**
 * Le vol sans terrain (CAP-112, ADR-212 D6, R-647) : quand une section dont le chunk n'est pas chargé est vide au lieu
 * d'être pleine (R-640).
 *
 * <p>Elle est vide dans trois cas, et pleine dans tous les autres : hors de la hauteur de construction de sa dimension ;
 * dans une dimension déclarée sans terrain ; au-dessus du sol estimé de sa colonne plus une marge. Logique pure : la
 * hauteur de construction, la déclaration et le sol estimé viennent de {@code dev.axion.forge}.
 */
public final class UnloadedSections {

    /** Pas de sol estimé : le cas 3 ne s'applique pas à la colonne. */
    public static final int NO_GROUND = Integer.MIN_VALUE;

    /** Pourquoi une section non chargée est vide, ou {@link #SOLID}. */
    public enum Reason {
        /** Pleine : rien ne dit qu'elle est vide (R-640). */
        SOLID,
        /** Hors de la hauteur de construction de sa dimension : rien n'y est bâti ni généré (cas 1). */
        OUTSIDE_BUILD_HEIGHT,
        /** Sa dimension est déclarée sans terrain (cas 2). */
        DECLARED_NONE,
        /** Au-dessus du sol estimé de sa colonne, marge comprise (cas 3). */
        ABOVE_GROUND
    }

    /**
     * Ce qu'on sait d'une colonne sans son chunk.
     *
     * @param minSection la plus basse section de la hauteur de construction
     * @param endSection la première section au-dessus de la hauteur de construction
     * @param declaredNone vrai si la dimension est déclarée sans terrain
     * @param ground le plus haut bloc du sol estimé de la colonne, ou {@link #NO_GROUND}
     * @param margin la marge au-dessus du sol estimé, en blocs, pour arbres et structures
     */
    public record Column(int minSection, int endSection, boolean declaredNone, int ground, int margin) {

        /**
         * {@return la première section que le sol estimé, marge comprise, laisse vide ; la hauteur de construction à
         * défaut}
         */
        int firstAboveGround() {
            if (ground == NO_GROUND) {
                return endSection;
            }
            long bottom = (long) ground + 1 + Math.max(0, margin);
            long section = Math.floorDiv(bottom + WorldTileGeometry.SECTION_SIZE - 1, WorldTileGeometry.SECTION_SIZE);
            return (int) Math.max(minSection, Math.min(endSection, section));
        }
    }

    private UnloadedSections() {}

    /**
     * {@return pourquoi la section est vide sans son chunk, ou {@link Reason#SOLID}}
     *
     * @param column ce qu'on sait de sa colonne
     * @param sectionY index de la section sur y
     */
    public static Reason section(Column column, int sectionY) {
        if (sectionY < column.minSection() || sectionY >= column.endSection()) {
            return Reason.OUTSIDE_BUILD_HEIGHT;
        }
        if (column.declaredNone()) {
            return Reason.DECLARED_NONE;
        }
        return sectionY >= column.firstAboveGround() ? Reason.ABOVE_GROUND : Reason.SOLID;
    }

    /**
     * {@return vrai si toute section de la colonne entre deux hauteurs serait vide sans son chunk} Le planificateur de
     * trajectoire ne demande pas une telle colonne (ADR-212 D6).
     *
     * @param column ce qu'on sait de la colonne
     * @param minY la plus basse hauteur, en blocs
     * @param maxY la plus haute, en blocs
     */
    public static boolean voidSpan(Column column, double minY, double maxY) {
        if (column.declaredNone()) {
            return true;
        }
        if (!(minY <= maxY)) {
            return false;
        }
        int low = WorldTileGeometry.sectionOfWorld(minY);
        int high = WorldTileGeometry.sectionOfWorld(maxY);
        // Les sections pleines sont celles de [minSection, firstAboveGround) : le couloir n'en touche aucune.
        return high < column.minSection() || low >= column.firstAboveGround();
    }
}
