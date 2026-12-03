package dev.axion.api.content;

import dev.axion.api.Experimental;
import java.util.Objects;
import java.util.UUID;

/**
 * Ce qu'une piste procédurale remet au canal d'un mod, à une image (ADR-190 D2, {@link ChannelSink}).
 *
 * <p>La position et l'orientation sont celles du node dans la pose courante de son corps : elles suivent les corps et
 * leurs joints, comme les caméras et les sièges ; ni les clips ni les pistes procédurales ne les déplacent.
 *
 * @param assembly l'identifiant de l'assembly, celui d'{@code Assembly.id()} au serveur
 * @param entityId l'identifiant de réseau de son entité chez ce client
 * @param definitionId sa definition
 * @param channel le canal, {@code <modId>:<nom>}
 * @param node le node que la piste nomme
 * @param value la valeur de la piste : sa source, puis son échelle, sa courbe, ses bornes, sa période, sa porte et son
 *     lissage, comme pour les canaux d'AXION
 * @param x position du node dans le monde, en blocs
 * @param y idem
 * @param z idem
 * @param qx orientation du node dans le monde, quaternion unitaire
 * @param qy idem
 * @param qz idem
 * @param qw idem
 */
@Experimental
public record ChannelOutput(UUID assembly, int entityId, String definitionId, String channel, String node,
        double value, double x, double y, double z, float qx, float qy, float qz, float qw) {

    /**
     * Refuse un champ absent.
     *
     * @param assembly voir le composant
     * @param entityId voir le composant
     * @param definitionId voir le composant
     * @param channel voir le composant
     * @param node voir le composant
     * @param value voir le composant
     * @param x voir le composant
     * @param y voir le composant
     * @param z voir le composant
     * @param qx voir le composant
     * @param qy voir le composant
     * @param qz voir le composant
     * @param qw voir le composant
     * @throws NullPointerException si un champ manque
     */
    public ChannelOutput {
        Objects.requireNonNull(assembly, "assembly");
        Objects.requireNonNull(definitionId, "definitionId");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(node, "node");
    }
}
