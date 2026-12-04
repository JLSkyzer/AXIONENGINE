package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import org.joml.Matrix4f;
import org.joml.Vector3d;

/**
 * La place dans le monde d'un socket qu'une definition déclare (9.3, ADR-191 D6) : où attacher, dessiner ou faire
 * partir quelque chose.
 *
 * <p>Un instantané pris à l'appel de {@link Assembly#socket} : le redemander pour suivre une assembly qui bouge. Il
 * suit le corps qui porte le node et ses joints, non un clip ni une piste procédurale qui déplacerait ce node.
 */
@Experimental
public interface Socket {

    /** {@return son nom, tel que la definition le déclare} */
    String name();

    /**
     * {@return sa transformation dans le monde : position et orientation} Une copie. Sa translation est en simple
     * précision, exacte au bloc près loin de l'origine ; {@link #worldPosition()} reste exacte. Au serveur, la pose de
     * son dernier tick ; au client, celle que l'image en cours dessine.
     */
    Matrix4f worldTransform();

    /** {@return sa position dans le monde, en double précision} Une copie. */
    Vector3d worldPosition();

    /**
     * {@return faux si l'assembly n'existe plus} Un socket dont la pièce porteuse sera détruite ou détachée le sera aussi
     * (R-940), quand la destruction existera (M6).
     */
    boolean isValid();

    /**
     * {@return l'écart que la déformation donne à sa position nominale, en mètres (R-941)} 0 tant qu'AXION ne déforme
     * pas (M6).
     */
    float misalignment();
}
