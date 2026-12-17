package dev.axion.physics;

import dev.axion.net.DimensionScaleMessage;

/**
 * L'environnement que le serveur a annoncé à ce client, et ce que son monde prédit en a reçu (ADR-214 D1).
 *
 * <p>Le monde prédit calcule comme le serveur, rejeux compris : il lui faut la même gravité, le même vent et le même air.
 * Le serveur les dit, avec l'échelle des distances, à chaque changement de dimension du joueur et de réglage ; ici ils
 * ne valent que pour la dimension qu'ils nomment. Sans annonce, l'environnement est celui d'une dimension que personne
 * ne règle au serveur : la gravité de son {@code physics.gravity}, que le handshake porte, sans vent, dans l'air
 * standard. La gravité du client ne compte donc plus : seule celle du serveur fait le monde prédit.
 *
 * <p>{@link #takeIfChanged} ne rend une commande que si l'environnement en vigueur diffère de celui du monde prédit ; un
 * monde prédit neuf le reçoit avant son premier pas.
 *
 * <p>Thread : le message arrive sur Netty, le pas prédit sur le fil principal ; les méthodes sont synchronisées.
 */
public final class ClientEnvironment {

    private DimensionScaleMessage announced;
    /** La gravité par défaut du serveur, celle de son handshake ; {@code NaN} avant lui. */
    private double serverGravity = Double.NaN;
    /** Ce que le monde prédit courant a reçu ; {@code null} : rien, un monde neuf. */
    private EnvironmentTable.Resolved sent;

    /**
     * Retient l'environnement que le serveur vient de dire.
     *
     * @param message le message
     */
    public synchronized void announce(DimensionScaleMessage message) {
        announced = message;
    }

    /** Un monde prédit neuf n'a rien reçu : l'environnement en vigueur lui repart au prochain pas en direct. */
    public synchronized void markChanged() {
        sent = null;
    }

    /** Une connexion qui se ferme : la suivante repart sans annonce. */
    public synchronized void reset() {
        announced = null;
        sent = null;
        serverGravity = Double.NaN;
    }

    /**
     * Retient la gravité par défaut du serveur, {@code physics.gravity} de son handshake.
     *
     * @param gravity en m/s²
     */
    public synchronized void serverGravity(double gravity) {
        serverGravity = gravity;
    }

    /**
     * {@return l'environnement en vigueur pour une dimension, de la gravité du handshake ; {@code null} avant lui}
     *
     * @param dimension la dimension du niveau du client, {@code <ns>:<chemin>}
     */
    public synchronized EnvironmentTable.Resolved effective(String dimension) {
        return Double.isNaN(serverGravity) ? null : effective(dimension, serverGravity);
    }

    /**
     * {@return l'environnement en vigueur pour une dimension : celui du serveur s'il nomme cette dimension, sinon celui
     * d'une dimension que personne ne règle}
     *
     * @param dimension la dimension du niveau du client, {@code <ns>:<chemin>}
     * @param serverGravity la gravité par défaut du serveur, {@code physics.gravity} du handshake, en m/s²
     */
    public synchronized EnvironmentTable.Resolved effective(String dimension, double serverGravity) {
        return announced != null && announced.dimension().equals(dimension) ? announced.environment()
                : EnvironmentTable.Resolved.standard(serverGravity);
    }

    /**
     * {@return ce que le serveur a annoncé d'une dimension, pour l'API au client} Les sources ne voyagent pas : chaque
     * champ est dit, de source {@code NONE}. Sans annonce pour cette dimension, {@link
     * dev.axion.api.physics.DimensionEnvironmentSetting#NONE}.
     *
     * @param dimension la dimension, {@code <ns>:<chemin>}
     */
    public synchronized dev.axion.api.physics.DimensionEnvironmentSetting announced(String dimension) {
        if (announced == null || !announced.dimension().equals(dimension)) {
            return dev.axion.api.physics.DimensionEnvironmentSetting.NONE;
        }
        EnvironmentTable.Resolved environment = announced.environment();
        dev.axion.api.physics.DistanceScaleSetting.Source none = dev.axion.api.physics.DistanceScaleSetting.Source.NONE;
        return new dev.axion.api.physics.DimensionEnvironmentSetting(new dev.axion.api.physics.DimensionEnvironment(
                environment.gravity(), environment.wind(), environment.air()), none, none, none);
    }

    /**
     * La commande qui règle le monde prédit, si ce qu'il a reçu n'est plus l'environnement en vigueur.
     *
     * @param dimension la dimension du niveau du client, {@code <ns>:<chemin>}
     * @param nativeDimension la clé de cette dimension pour le natif
     * @param serverGravity la gravité par défaut du serveur, en m/s²
     * @return la commande, ou un flux vide si rien n'a changé
     */
    public synchronized SimCommandStream takeIfChanged(String dimension, long nativeDimension, double serverGravity) {
        EnvironmentTable.Resolved now = effective(dimension, serverGravity);
        SimCommandStream stream = new SimCommandStream();
        if (now.equals(sent)) {
            return stream;
        }
        sent = now;
        return now.encode(stream, nativeDimension);
    }
}
