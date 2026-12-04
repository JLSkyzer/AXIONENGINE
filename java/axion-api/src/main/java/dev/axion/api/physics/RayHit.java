package dev.axion.api.physics;

import dev.axion.api.Experimental;
import dev.axion.api.assembly.Assembly;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.world.phys.Vec3;

/**
 * Ce qu'un rayon a touché (ADR-191 D5).
 *
 * @param assembly l'assembly touchée
 * @param point le point d'impact, en coordonnées monde
 * @param normal la normale de la surface, unitaire, qui part de la forme vers le départ du rayon
 * @param distance la distance du départ à l'impact, en blocs
 * @param node le nom du node du modèle qui porte la forme touchée ; vide pour la forme de l'asset entier
 * @param part le nom de la pièce déclarée qui tient ce node ; vide hors de toute pièce
 */
@Experimental
public record RayHit(Assembly assembly, Vec3 point, Vec3 normal, double distance, Optional<String> node,
        Optional<String> part) {

    /**
     * Refuse un champ absent.
     *
     * @param assembly voir le composant
     * @param point voir le composant
     * @param normal voir le composant
     * @param distance voir le composant
     * @param node voir le composant
     * @param part voir le composant
     * @throws NullPointerException si un champ manque
     */
    public RayHit {
        Objects.requireNonNull(assembly, "assembly");
        Objects.requireNonNull(point, "point");
        Objects.requireNonNull(normal, "normal");
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(part, "part");
    }
}
