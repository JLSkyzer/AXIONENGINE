package dev.axion.api.physics;

import dev.axion.api.Experimental;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;

/**
 * La masse d'une assembly, ses corps dynamiques réunis (CAP-114, ADR-211 D10) : ce que le moteur simule, densités des
 * pièces ou masse déclarée (R-622), réglages d'instance compris.
 *
 * @param mass la masse, en kg
 * @param centerOfMass le centre de masse, en coordonnées du monde
 * @param inertia le tenseur d'inertie autour du centre de masse, dans le repère du monde, en kg·m² ; une copie
 */
@Experimental
public record MassProperties(double mass, Vec3 centerOfMass, Matrix3dc inertia) {

    /**
     * Valide et copie.
     *
     * @param mass la masse
     * @param centerOfMass le centre de masse
     * @param inertia le tenseur d'inertie
     * @throws IllegalArgumentException si la masse n'est pas positive et finie
     */
    public MassProperties {
        Objects.requireNonNull(centerOfMass, "centerOfMass");
        Objects.requireNonNull(inertia, "inertia");
        if (!(mass > 0 && Double.isFinite(mass))) {
            throw new IllegalArgumentException("mass : " + mass + " n'est pas une masse positive et finie");
        }
        inertia = new Matrix3d(inertia);
    }
}
