package dev.axion.api.quality;

import dev.axion.api.Experimental;
import java.util.Objects;
import java.util.Optional;

/**
 * Les crans de dégradation du rendu chez ce joueur (§19.12) : ce que le gouverneur a retiré pour tenir son budget de
 * préparation, dans l'ordre.
 *
 * @param stepsTaken crans pris
 * @param stepsAvailable crans que le rendu peut prendre au plus dans l'état présent
 * @param lodBias niveaux de détail retirés, de 0 à 2
 * @param distance distance de rendu en vigueur, en blocs
 * @param detailsHidden vrai si les nodes de détail et d'intérieur sont masqués
 * @param instanceCap plafond d'assemblies dessinées
 * @param cause le dernier cran pris ou rendu, avec sa cause, ou vide
 */
@Experimental
public record RenderQuality(int stepsTaken, int stepsAvailable, int lodBias, double distance, boolean detailsHidden,
        long instanceCap, Optional<String> cause) {

    /**
     * Refuse un champ absent.
     *
     * @param stepsTaken voir le composant
     * @param stepsAvailable voir le composant
     * @param lodBias voir le composant
     * @param distance voir le composant
     * @param detailsHidden voir le composant
     * @param instanceCap voir le composant
     * @param cause voir le composant
     * @throws NullPointerException si la cause manque
     */
    public RenderQuality {
        Objects.requireNonNull(cause, "cause");
    }
}
