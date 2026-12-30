package dev.axion.world;

/**
 * Le sol qu'un client estime pour une colonne dont il n'a pas le chunk (R-647, cas 3, amendement A414) : le plus haut bloc
 * de ses voisines chargées les plus proches.
 *
 * <p>Le client n'a pas le générateur de la dimension, que le serveur interroge pour le même cas. Il a les hauteurs des
 * chunks déjà reçus : à grande vitesse, celui qui manque est presque toujours collé à un chunk présent. La marge de
 * {@code world.terrain.ground_margin} couvre le relief d'une colonne à l'autre ; un relief plus haut n'est pas vu, et la
 * correction du serveur ramène l'engin. Logique pure : les hauteurs viennent de {@code dev.axion.forge}.
 */
public final class NeighbourGround {

    /** Les hauteurs que le client connaît. */
    @FunctionalInterface
    public interface Heights {

        /**
         * {@return le plus haut bloc de la colonne, ou {@link UnloadedSections#NO_GROUND} sans son chunk} Une colonne
         * chargée et vide rend un bloc sous la hauteur de construction.
         *
         * @param chunkX la colonne
         * @param chunkZ la colonne
         */
        int top(int chunkX, int chunkZ);
    }

    private NeighbourGround() {}

    /**
     * {@return le sol estimé de la colonne : le plus haut bloc du premier anneau de voisines qui en a une de chargée, ou
     * {@link UnloadedSections#NO_GROUND} sans voisine chargée à portée}
     *
     * @param heights les hauteurs connues
     * @param chunkX la colonne sans chunk
     * @param chunkZ la colonne sans chunk
     * @param reach la portée, en colonnes
     */
    public static int estimate(Heights heights, int chunkX, int chunkZ, int reach) {
        for (int ring = 1; ring <= reach; ring++) {
            int highest = UnloadedSections.NO_GROUND;
            for (int dx = -ring; dx <= ring; dx++) {
                // Les deux bords de l'anneau en entier, ses deux bouts seulement entre eux.
                int step = Math.abs(dx) == ring ? 1 : 2 * ring;
                for (int dz = -ring; dz <= ring; dz += step) {
                    highest = Math.max(highest, heights.top(chunkX + dx, chunkZ + dz));
                }
            }
            if (highest != UnloadedSections.NO_GROUND) {
                return highest;
            }
        }
        return UnloadedSections.NO_GROUND;
    }
}
