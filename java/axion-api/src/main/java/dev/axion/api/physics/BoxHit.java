package dev.axion.api.physics;

import dev.axion.api.Experimental;
import dev.axion.api.assembly.Assembly;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;

/**
 * Ce qu'une boîte touche d'une assembly (ADR-243 D8, CAP-123) : le résultat de {@link PhysicsService#overlap} ou de {@link
 * PhysicsService#sweep}.
 *
 * @param assembly l'assembly touchée
 * @param body le rang du corps touché dans sa definition
 * @param collider le rang du collider touché parmi ceux de son corps
 * @param fraction pour un balayage, la part du déplacement parcourue avant le contact, de 0 à 1 ; 0 pour un recouvrement
 * @param depth pour un recouvrement, la profondeur de pénétration, en mètres ; 0 pour un balayage
 * @param normal la normale, du collider vers la boîte : pour un recouvrement, celle de la plus courte sortie
 */
@Experimental
public record BoxHit(Assembly assembly, int body, int collider, double fraction, double depth, Vec3 normal) {

    /**
     * Valide ses composants.
     *
     * @param assembly l'assembly touchée
     * @param body le rang du corps touché
     * @param collider le rang du collider touché
     * @param fraction la part du déplacement parcourue, pour un balayage
     * @param depth la profondeur de pénétration, pour un recouvrement
     * @param normal la normale
     * @throws NullPointerException si l'assembly ou la normale est {@code null}
     */
    public BoxHit {
        Objects.requireNonNull(assembly, "assembly");
        Objects.requireNonNull(normal, "normal");
    }
}
