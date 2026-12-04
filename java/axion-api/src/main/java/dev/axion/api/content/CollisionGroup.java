package dev.axion.api.content;

import dev.axion.api.Experimental;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Un groupe de collision qu'un mod déclare (ADR-191 D4, R-980).
 *
 * @param id identifiant, {@code <modId>:<chemin>}
 * @param collidesWith les groupes qu'une definition de ce groupe heurte quand elle n'en déclare pas, réservés d'abord ;
 *     vide : le groupe ne déclare rien, et heurte tout
 */
@Experimental
public record CollisionGroup(String id, Optional<List<String>> collidesWith) {

    /**
     * Refuse un champ absent et fige la liste.
     *
     * @param id voir le composant
     * @param collidesWith voir le composant
     * @throws NullPointerException si un champ ou un élément manque
     */
    public CollisionGroup {
        Objects.requireNonNull(id, "id");
        collidesWith = collidesWith.map(List::copyOf);
    }
}
