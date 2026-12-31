package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.physics.BoxHit;
import dev.axion.bridge.NativeBridge;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * {@code overlap} et {@code sweep} du monde déformé (ADR-243 D8, CAP-123) : une boîte contre les formes des assemblies, par
 * l'essai que la collision des entités utilise déjà ({@code axion_collide_box_assembly} au serveur, celui de la definition
 * posée au client). Aucune nouvelle fonction native : la lecture se fait contre les formes que la déformation a refaites
 * (ADR-238), hors du budget des rayons.
 */
final class AssemblyBoxQueries {

    /** La marge autour d'une emprise, celle de la collision et des rayons. */
    private static final double MARGIN = 0.25;

    private AssemblyBoxQueries() {}

    private static void requireThread(Level level) {
        if (level.isClientSide()) {
            AuthoritativeThread.requireClient();
        } else {
            AuthoritativeThread.require();
        }
    }

    private static void requireFinite(Vec3 vector, String name) {
        if (!Double.isFinite(vector.x) || !Double.isFinite(vector.y) || !Double.isFinite(vector.z)) {
            throw new IllegalArgumentException(name + " : des coordonnées finies attendues, pas " + vector);
        }
    }

    private static void requireFinite(AABB box) {
        requireFinite(new Vec3(box.minX, box.minY, box.minZ), "box");
        requireFinite(new Vec3(box.maxX, box.maxY, box.maxZ), "box");
    }

    /** {@link dev.axion.api.physics.PhysicsService#overlap}. */
    static List<BoxHit> overlap(Level level, AABB box, Assembly excluded) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(box, "box");
        requireFinite(box);
        requireThread(level);
        List<BoxHit> hits = new ArrayList<>();
        for (AxionEntity assembly : AssemblyIndex.near(level, box.inflate(MARGIN))) {
            if (excluded != null && assembly.getUUID().equals(excluded.id())) {
                continue;
            }
            BoxHit hit = test(assembly, NativeBridge.COLLIDE_PENETRATION, box, Vec3.ZERO);
            if (hit != null) {
                hits.add(hit);
            }
        }
        hits.sort(Comparator.comparingDouble(BoxHit::depth).reversed());
        return List.copyOf(hits);
    }

    /** {@link dev.axion.api.physics.PhysicsService#sweep}. */
    static Optional<BoxHit> sweep(Level level, AABB box, Vec3 motion, Assembly excluded) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(box, "box");
        Objects.requireNonNull(motion, "motion");
        requireFinite(box);
        requireFinite(motion, "motion");
        requireThread(level);
        BoxHit best = null;
        for (AxionEntity assembly : AssemblyIndex.near(level, box.expandTowards(motion).inflate(MARGIN))) {
            if (excluded != null && assembly.getUUID().equals(excluded.id())) {
                continue;
            }
            // Une boîte déjà dedans touche à 0 : le départ à l'intérieur se juge avant le balayage.
            BoxHit inside = test(assembly, NativeBridge.COLLIDE_PENETRATION, box, Vec3.ZERO);
            BoxHit hit = inside != null
                    ? new BoxHit(inside.assembly(), inside.body(), inside.collider(), 0.0, 0.0, inside.normal())
                    : test(assembly, NativeBridge.COLLIDE_SWEEP, box, motion);
            if (hit != null && (best == null || hit.fraction() < best.fraction())) {
                best = hit;
            }
        }
        return Optional.ofNullable(best);
    }

    /** {@return ce que cette boîte immobile touche de cette assembly, sous la forme que sa déformation a refaite, ou {@code null}} */
    static BoxHit touch(AxionEntity assembly, AABB box) {
        return test(assembly, NativeBridge.COLLIDE_PENETRATION, box, Vec3.ZERO);
    }

    /** {@return ce que la boîte touche de cette assembly, ou {@code null}} */
    private static BoxHit test(AxionEntity assembly, int mode, AABB box, Vec3 motion) {
        long key = assembly.collisionKey();
        double[] poses = assembly.collisionPoses();
        if (key == 0L || poses == null) {
            return null;
        }
        int count = poses.length / NativeBridge.COLLIDE_POSE;
        double[] input = {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, motion.x, motion.y, motion.z};
        double[] out = new double[NativeBridge.COLLIDE_OUTPUT];
        if (AxionEntities.collider(assembly).collide(key, mode, poses, count, input, out) != NativeBridge.OK
                || out[0] <= 0.5) {
            return null;
        }
        Vec3 normal = new Vec3(out[3], out[4], out[5]);
        boolean penetration = mode == NativeBridge.COLLIDE_PENETRATION;
        return new BoxHit(ForgeAxionApi.view(assembly), (int) out[1], (int) out[6], penetration ? 0.0 : out[2],
                penetration ? out[2] : 0.0, normal);
    }
}
