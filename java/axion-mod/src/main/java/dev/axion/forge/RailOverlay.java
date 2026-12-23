package dev.axion.forge;

import dev.axion.world.RailBlockPaths.Path;
import dev.axion.world.RailNetwork;
import java.util.List;

/**
 * Les voies du monde que l'overlay {@code rails} trace (ADR-218 D10) : celles du serveur intégré quand il y en a un, sinon
 * celles que le client construit pour prédire (D9). Chaque côté publie son {@link RailNetwork} en le créant.
 */
public final class RailOverlay {

    private static volatile RailNetwork server;
    private static volatile RailNetwork client;
    private static volatile long clientDimension;

    private RailOverlay() {}

    /**
     * Publie, ou oublie avec {@code null}, les voies du serveur.
     *
     * @param network ses voies
     */
    public static void publishServer(RailNetwork network) {
        server = network;
    }

    /**
     * Publie, ou oublie avec {@code null}, les voies que le client construit.
     *
     * @param network ses voies
     * @param dimension la dimension de son monde prédit
     */
    public static void publishClient(RailNetwork network, long dimension) {
        client = network;
        clientDimension = dimension;
    }

    /**
     * {@return les voies de la dimension, par identifiant, vides sans aucune}
     *
     * @param dimension la clé native de la dimension
     */
    public static List<Path> tracks(long dimension) {
        RailNetwork network = server;
        if (network != null && network.trackCount(dimension) > 0) {
            return List.copyOf(network.tracks(dimension).values());
        }
        network = client;
        if (network != null && clientDimension == dimension) {
            return List.copyOf(network.tracks(dimension).values());
        }
        return List.of();
    }
}
