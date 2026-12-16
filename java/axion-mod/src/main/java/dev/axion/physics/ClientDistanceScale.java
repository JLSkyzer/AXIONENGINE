package dev.axion.physics;

import dev.axion.api.physics.DistanceScale;
import dev.axion.net.DimensionScaleMessage;

/**
 * L'échelle des distances que le serveur a annoncée à ce client, et ce que son monde prédit en a reçu (ADR-207 D5).
 *
 * <p>Le monde prédit calcule comme le serveur, rejeux compris ; il lui faut donc la même échelle. Le serveur la dit à
 * chaque changement de dimension du joueur et de réglage ; ici elle ne vaut que pour la dimension qu'elle nomme — un
 * client qui a changé de dimension avant d'avoir reçu la suite n'applique rien plutôt que l'échelle d'une autre.
 * {@link #takeIfChanged} ne rend une commande que si le réglage en vigueur diffère de celui du monde prédit.
 *
 * <p>Thread : le message arrive sur Netty, le pas prédit sur le fil principal ; les méthodes sont synchronisées.
 */
public final class ClientDistanceScale {

    private DimensionScaleMessage announced;
    /** Ce que le monde prédit courant a reçu ; {@code null} : rien, un monde neuf. */
    private DistanceScale sent;

    /**
     * Retient l'échelle que le serveur vient de dire.
     *
     * @param message le message
     */
    public synchronized void announce(DimensionScaleMessage message) {
        announced = message;
    }

    /** Un monde prédit neuf n'a rien reçu : l'échelle en vigueur lui repart au prochain pas en direct. */
    public synchronized void markChanged() {
        sent = null;
    }

    /** Une connexion qui se ferme : la suivante repart sans échelle. */
    public synchronized void reset() {
        announced = null;
        sent = null;
    }

    /**
     * {@return l'échelle en vigueur pour une dimension : celle du serveur si elle nomme cette dimension, sinon aucune}
     *
     * @param dimension la dimension du niveau du client, {@code <ns>:<chemin>}
     */
    public synchronized DistanceScale effective(String dimension) {
        return announced != null && announced.dimension().equals(dimension) ? announced.scale() : DistanceScale.NONE;
    }

    /**
     * La commande qui règle le monde prédit, si ce qu'il a reçu n'est plus le réglage en vigueur.
     *
     * @param dimension la dimension du niveau du client, {@code <ns>:<chemin>}
     * @param nativeDimension la clé de cette dimension pour le natif
     * @return la commande, ou un flux vide si rien n'a changé
     */
    public synchronized SimCommandStream takeIfChanged(String dimension, long nativeDimension) {
        DistanceScale now = effective(dimension);
        SimCommandStream stream = new SimCommandStream();
        if (now.equals(sent) || (sent == null && now.isNone())) {
            return stream;
        }
        sent = now;
        return stream.setDistanceScale(nativeDimension, (float) now.scale(), (float) now.near(), (float) now.far(),
                now.axes() == DistanceScale.Axes.ALL);
    }
}
