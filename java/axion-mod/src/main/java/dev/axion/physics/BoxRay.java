package dev.axion.physics;

import java.util.Optional;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Le rayon du mode approché (ADR-193 D3, R-1775) : contre une boîte englobante, sa face d'entrée. Logique pure. */
public final class BoxRay {

    private static final double ON_FACE = 1.0e-7;

    private BoxRay() {}

    /** Un impact contre une boîte : la distance depuis le départ, le point et la normale de la face. */
    public record Hit(double distance, Vec3 point, Vec3 normal) {}

    /**
     * {@return l'entrée du segment dans la boîte, ou vide} Parti de l'intérieur : distance 0, normale opposée au rayon.
     *
     * @param box la boîte
     * @param from le départ
     * @param to l'arrivée, distincte du départ
     */
    public static Optional<Hit> cast(AABB box, Vec3 from, Vec3 to) {
        Vec3 direction = to.subtract(from).normalize();
        if (box.contains(from)) {
            return Optional.of(new Hit(0.0, from, direction.reverse()));
        }
        return box.clip(from, to).map(point -> new Hit(point.distanceTo(from), point, face(box, point, direction)));
    }

    /** {@return la normale de la face par laquelle le rayon entre en ce point} */
    private static Vec3 face(AABB box, Vec3 point, Vec3 direction) {
        if (direction.x > 0 && Math.abs(point.x - box.minX) < ON_FACE) {
            return new Vec3(-1, 0, 0);
        }
        if (direction.x < 0 && Math.abs(point.x - box.maxX) < ON_FACE) {
            return new Vec3(1, 0, 0);
        }
        if (direction.y > 0 && Math.abs(point.y - box.minY) < ON_FACE) {
            return new Vec3(0, -1, 0);
        }
        if (direction.y < 0 && Math.abs(point.y - box.maxY) < ON_FACE) {
            return new Vec3(0, 1, 0);
        }
        if (direction.z > 0 && Math.abs(point.z - box.minZ) < ON_FACE) {
            return new Vec3(0, 0, -1);
        }
        if (direction.z < 0 && Math.abs(point.z - box.maxZ) < ON_FACE) {
            return new Vec3(0, 0, 1);
        }
        return direction.reverse();
    }
}
