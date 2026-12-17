package dev.axion.forge;

import dev.axion.diag.TrajectoryMetrics;
import dev.axion.world.DimensionId;
import dev.axion.world.TrajectoryPlanner;
import dev.axion.world.TrajectoryPlanner.Column;
import dev.axion.world.TrajectoryPlanner.Course;
import dev.axion.world.TrajectoryPlanner.Limits;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntSupplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Le chargement de la trajectoire des véhicules pilotés (ADR-212 D1, D4, D5, CAP-35) : la part Forge de
 * {@link TrajectoryPlanner}. Chaque tick, les véhicules dont un joueur tient le siège {@code driver} disent leur
 * course, et les colonnes du plan reçoivent un ticket {@code axion_trajectoire}, renouvelé tant qu'elles y sont et
 * qui expire seul.
 *
 * <p>Le ticket, de rayon 0, donne le chunk complet sans le faire tourner : ni ses entités ni ses blocs ne tournent.
 * La construction des tuiles, elle, ne charge toujours rien (R-640) : elle bâtit la section quand le chunk est là.
 * Seul {@code dev.axion.forge} touche Forge et Minecraft (R-401). Sur le thread du serveur seul.
 */
public final class TrajectoryRuntime {

    /** La durée de vie d'un ticket non renouvelé, en ticks : celle d'un ticket d'ensemble (ADR-171 Q9). */
    static final int TICKET_TICKS = 40;

    private static final TicketType<ChunkPos> TICKET =
            TicketType.create("axion_trajectoire", Comparator.comparingLong(ChunkPos::toLong), TICKET_TICKS);

    private static TrajectoryRuntime current;

    private final MinecraftServer server;
    private final AssemblyRuntime assemblies;
    private final Limits limits;
    private final IntSupplier degradation;
    private final TrajectoryPlanner planner = new TrajectoryPlanner();
    /** Les colonnes tenues au dernier tick. */
    private List<Column> held = List.of();

    /**
     * @param server serveur courant
     * @param assemblies les assemblies dotées d'un corps
     * @param limits les bornes {@code world.trajectory.*} du serveur
     * @param degradation palier de la dégradation de la simulation (FM-21), lu à chaque tick
     */
    TrajectoryRuntime(MinecraftServer server, AssemblyRuntime assemblies, Limits limits, IntSupplier degradation) {
        this.server = server;
        this.assemblies = assemblies;
        this.limits = limits;
        this.degradation = degradation;
    }

    /**
     * Installe l'instance du serveur, ou l'oublie avec {@code null}.
     *
     * @param runtime l'instance
     */
    static void install(TrajectoryRuntime runtime) {
        current = runtime;
    }

    /** {@return l'instance du serveur, ou {@code null} hors d'un serveur} */
    static TrajectoryRuntime current() {
        return current;
    }

    /** {@return les colonnes tenues au dernier tick, les plus proches d'abord} */
    List<Column> held() {
        return held;
    }

    /** Un tick du serveur, après que les états du pas ont été appliqués aux entités. */
    void tick() {
        AuthoritativeThread.require();
        if (limits.off()) {
            return;
        }
        List<Course> courses = new ArrayList<>();
        assemblies.forEachBody((assembly, speed) -> {
            if (!assembly.isRemoved() && assembly.declaresVehicle() && assembly.driverName() != null) {
                courses.add(course(assembly));
            }
        });
        Map<Long, ServerLevel> levels = new HashMap<>();
        for (ServerLevel level : server.getAllLevels()) {
            levels.put(DimensionId.of(level.dimension().location().toString()), level);
        }
        TrajectoryPlanner.Plan plan = planner.plan(courses, limits, degradation.getAsInt(), server.getTickCount(),
                column -> {
                    ServerLevel level = levels.get(column.dimension());
                    return level != null && level.getChunkSource().getChunkNow(column.x(), column.z()) != null;
                });
        for (Column column : plan.hold()) {
            ServerLevel level = levels.get(column.dimension());
            if (level != null) {
                ChunkPos pos = new ChunkPos(column.x(), column.z());
                level.getChunkSource().addRegionTicket(TICKET, pos, 0, pos);
            }
        }
        held = plan.hold();
        TrajectoryMetrics.GLOBAL.tick(courses.size(), plan);
    }

    /** La course d'un véhicule : sa pose, ses vitesses du dernier pas, et ce que son ensemble occupe. */
    private static Course course(AxionEntity vehicle) {
        ServerLevel level = (ServerLevel) vehicle.level();
        double x = vehicle.getX();
        double z = vehicle.getZ();
        double reach = reach(vehicle.getBoundingBox(), x, z);
        AttachmentRuntime attachments = AttachmentRuntime.current();
        if (attachments != null) {
            for (UUID member : attachments.ensemble(vehicle)) {
                Entity other = level.getEntity(member);
                if (other != null) {
                    reach = Math.max(reach, reach(other.getBoundingBox(), x, z));
                }
            }
        }
        Vec3 velocity = vehicle.currentVelocity(false);
        return new Course(DimensionId.of(level.dimension().location().toString()), x, z, velocity.x, velocity.z,
                vehicle.currentVelocity(true).y, reach);
    }

    /** {@return la demi-largeur, autour de {@code (x, z)}, du carré qui contient la boîte} */
    private static double reach(AABB box, double x, double z) {
        return Math.max(Math.max(Math.abs(box.minX - x), Math.abs(box.maxX - x)),
                Math.max(Math.abs(box.minZ - z), Math.abs(box.maxZ - z)));
    }
}
