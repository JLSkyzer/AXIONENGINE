package dev.axion.api.vehicle;

import dev.axion.api.Experimental;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

/**
 * Écoute les pieds d'un marcheur qui se posent et se lèvent (ADR-219 D9, CAP-64) : le bruit d'un pas, la poussière d'un
 * sol, une trace. Appelé sur le thread du serveur, une fois par changement d'appui d'une patte.
 */
@Experimental
public interface LegListener {

    /**
     * Un pied se pose.
     *
     * @param assembly l'identifiant de l'assembly
     * @param leg le nom de la patte
     * @param foot le point du pied, dans le monde
     * @param ground le bloc sous le pied
     */
    default void footDown(java.util.UUID assembly, String leg, Vec3 foot, BlockPos ground) {}

    /**
     * Un pied se pose, sur un sol dont le matériau est connu ou non : le bruit du pas peut en dépendre. Sans
     * redéfinition, c'est {@link #footDown(java.util.UUID, String, Vec3, BlockPos)}.
     *
     * @param assembly l'identifiant de l'assembly
     * @param leg le nom de la patte
     * @param foot le point du pied, dans le monde
     * @param ground le bloc sous le pied
     * @param surface l'identifiant du matériau physique du sol ; vide s'il n'en déclare pas
     */
    default void footDown(java.util.UUID assembly, String leg, Vec3 foot, BlockPos ground,
            Optional<ResourceLocation> surface) {
        footDown(assembly, leg, foot, ground);
    }

    /**
     * Un pied se lève.
     *
     * @param assembly l'identifiant de l'assembly
     * @param leg le nom de la patte
     * @param foot le point du pied, dans le monde
     */
    default void footUp(java.util.UUID assembly, String leg, Vec3 foot) {}
}
