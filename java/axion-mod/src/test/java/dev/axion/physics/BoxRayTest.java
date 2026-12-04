package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-193 D3, R-1775 : le rayon du mode approché, contre une boîte englobante. */
class BoxRayTest {

    private static final AABB BOX = new AABB(0, 0, 0, 2, 1, 1);

    private static void hit(Vec3 from, Vec3 to, double distance, Vec3 normal) {
        BoxRay.Hit hit = BoxRay.cast(BOX, from, to).orElseThrow();
        assertEquals(distance, hit.distance(), 1e-9, "distance");
        assertTrue(hit.normal().distanceTo(normal) < 1e-9, "normale " + hit.normal());
        assertTrue(hit.point().distanceTo(from.add(to.subtract(from).normalize().scale(distance))) < 1e-9,
                "point " + hit.point());
    }

    @Test
    @DisplayName("Le point d'entrée, sa distance et la face de la boîte")
    void faces() {
        hit(new Vec3(1, 3, 0.5), new Vec3(1, -1, 0.5), 2, new Vec3(0, 1, 0));
        hit(new Vec3(1, -2, 0.5), new Vec3(1, 3, 0.5), 2, new Vec3(0, -1, 0));
        hit(new Vec3(-3, 0.5, 0.5), new Vec3(1, 0.5, 0.5), 3, new Vec3(-1, 0, 0));
        hit(new Vec3(5, 0.5, 0.5), new Vec3(1, 0.5, 0.5), 3, new Vec3(1, 0, 0));
        hit(new Vec3(1, 0.5, 4), new Vec3(1, 0.5, 0), 3, new Vec3(0, 0, 1));
        hit(new Vec3(1, 0.5, -1), new Vec3(1, 0.5, 1), 1, new Vec3(0, 0, -1));
    }

    @Test
    @DisplayName("Parti de l'intérieur : distance 0, la normale opposée au rayon")
    void dedans() {
        hit(new Vec3(1, 0.5, 0.5), new Vec3(1, -2, 0.5), 0, new Vec3(0, 1, 0));
    }

    @Test
    @DisplayName("À côté, ou arrêté avant : rien")
    void rien() {
        assertTrue(BoxRay.cast(BOX, new Vec3(5, 3, 0.5), new Vec3(5, -1, 0.5)).isEmpty());
        assertTrue(BoxRay.cast(BOX, new Vec3(1, 4, 0.5), new Vec3(1, 2, 0.5)).isEmpty());
    }
}
