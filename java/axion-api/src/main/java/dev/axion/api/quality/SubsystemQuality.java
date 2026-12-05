package dev.axion.api.quality;

import dev.axion.api.Experimental;
import java.util.Objects;
import java.util.Optional;

/**
 * Le niveau d'un sous-système chez ce joueur (table 24.2).
 *
 * @param name son nom, celui de l'option {@code quality.<nom>}
 * @param level son niveau, de 0 (éteint, Q-0) à 4 (ultra, Q-4)
 * @param forced vrai si une option, une commande ou un mod (R-848) l'impose ; le gouverneur ne le change alors jamais
 *     (R-840)
 * @param constraint pourquoi un niveau forcé n'est pas tenu tel quel, ou vide
 * @param cause le dernier changement du gouverneur, métrique, valeur et budget en une ligne, ou vide
 */
@Experimental
public record SubsystemQuality(String name, int level, boolean forced, Optional<String> constraint,
        Optional<String> cause) {

    /**
     * Refuse un champ absent.
     *
     * @param name voir le composant
     * @param level voir le composant
     * @param forced voir le composant
     * @param constraint voir le composant
     * @param cause voir le composant
     * @throws NullPointerException si un champ manque
     */
    public SubsystemQuality {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(constraint, "constraint");
        Objects.requireNonNull(cause, "cause");
    }
}
