package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Un choc d'une assembly, tel que le moteur le rapporte à ses écouteurs (ADR-187 D2). Pour un choc entre deux assemblies,
 * chacune reçoit le sien : la normale de l'une est l'opposée de celle de l'autre.
 *
 * @param kind la nature de l'autre partie
 * @param otherAssembly l'autre assembly ; {@code null} sauf pour {@link Kind#ASSEMBLY}
 * @param otherEntity l'entité heurtée ; {@code null} sauf pour {@link Kind#ENTITY}
 * @param point le point de contact, dans le monde
 * @param normal la normale du contact, unitaire, de l'assembly vers l'autre partie
 * @param impulse l'impulsion normale du choc, en N·s
 * @param approachSpeed la vitesse relative d'approche au point, en m/s, projetée sur la normale
 * @param node le node de l'assembly que le moteur désigne, tel qu'il le rapporte
 * @param otherNode celui de l'autre assembly ; 0 sinon
 */
@Experimental
public record Contact(Kind kind, Assembly otherAssembly, Entity otherEntity, Vec3 point, Vec3 normal, double impulse,
        double approachSpeed, int node, int otherNode) {

    /** Ce que l'assembly a heurté. */
    public enum Kind {
        /** Une autre assembly. */
        ASSEMBLY,
        /** Une entité de Minecraft, joueur compris. */
        ENTITY,
        /** Le monde : les blocs. */
        WORLD
    }
}
