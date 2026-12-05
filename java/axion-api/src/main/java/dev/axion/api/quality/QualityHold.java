package dev.axion.api.quality;

import dev.axion.api.Experimental;

/**
 * Un niveau de qualité qu'un mod tient chez ce joueur (ADR-192 D10, R-848), jusqu'à ce qu'il le rende. Il se prend par
 * {@link dev.axion.api.AxionApi#forceQuality}.
 *
 * <p>Le joueur passe toujours devant : tant qu'il force lui-même ce sous-système, la prise reste mais ne s'applique
 * pas ({@link #active()} est faux) ; elle reprend quand il le rend à l'automatique. Quitter le monde rend la prise.
 *
 * <p>Thread : le thread principal du client.
 */
@Experimental
public interface QualityHold {

    /** {@return le modId qui tient la prise, tel qu'il s'est nommé} */
    String modId();

    /** {@return le nom du sous-système tenu, comme {@code skinning}} */
    String subsystem();

    /** {@return le niveau demandé, de 0 (Q-0) à 4 (Q-4)} */
    int level();

    /** {@return vrai si le niveau demandé est celui qui s'impose au gouverneur en ce moment} */
    boolean active();

    /** {@return vrai si la prise est rendue : par {@link #release()} ou au départ du monde} */
    boolean released();

    /**
     * Rend le sous-système. Rendre deux fois ne fait rien.
     *
     * @throws IllegalStateException hors du thread principal du client
     */
    void release();
}
