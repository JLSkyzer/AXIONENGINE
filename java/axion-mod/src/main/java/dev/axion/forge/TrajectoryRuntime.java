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
 * <p>Depuis la tranche 3 d'ADR-212 : une assembly dont un mod demande le chargement par l'API y a droit aussi (Q3,
 * CAP-97), et toute assembly qui atteindrait une section non prête s'arrête avant, sans choc (Q2, R-648).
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

    private static volatile TrajectoryRuntime current;

    /**
     * L'heure, en nanosecondes, de la dernière lecture du plan par l'overlay {@code trajectory} du client intégré : le
     * serveur ne publie le plan que dans les {@link #OVERLAY_NANOS} qui suivent (R-2280 : éteint, il ne produit rien).
     */
    private static volatile long overlayReadAt = Long.MIN_VALUE;

    /** La durée pendant laquelle une lecture de l'overlay fait publier le plan : deux secondes. */
    private static final long OVERLAY_NANOS = 2_000_000_000L;

    private final MinecraftServer server;
    private final AssemblyRuntime assemblies;
    private final Limits limits;
    private final IntSupplier degradation;
    /** Ce qu'une section non chargée a de vide (ADR-212 D6) : une colonne toute vide n'est pas demandée. */
    private final UnloadedTerrain unloaded;
    private final TrajectoryPlanner planner = new TrajectoryPlanner();
    /** Les colonnes tenues au dernier tick ; lues aussi par l'overlay du client intégré. */
    private volatile List<Column> held = List.of();
    /** Ce que chaque véhicule a obtenu au dernier tick, et les bornes appliquées (ADR-212 D8). */
    private volatile Map<UUID, TrajectoryPlanner.Report> reports = Map.of();
    private volatile Limits applied;
    private volatile List<Column> emptied = List.of();
    /** Les colonnes du dernier plan par dimension, pour l'overlay ; publiées seulement quand il les lit. */
    private volatile Map<Long, List<OverlayColumn>> overlay = Map.of();
    /** Vrai si un mod peut demander le chargement par l'API (Q3, {@code world.trajectory.allow_api}). */
    private final boolean allowApi;
    /** Le dernier tick où le journal a dit l'arrêt d'une assembly devant le terrain (ADR-212 D8). */
    private final Map<UUID, Long> journaled = new HashMap<>();
    /** Les voies du monde que le natif tient, par dimension puis identifiant : de quoi suivre un véhicule sur rails. */
    private final java.util.function.BiFunction<Long, Integer, dev.axion.world.RailBlockPaths.Path> railPaths;

    /** Une ligne de journal par assembly arrêtée, au plus une fois par minute (ADR-212 D8). */
    private static final long JOURNAL_TICKS = 1200;

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("axion");

    /**
     * @param server serveur courant
     * @param assemblies les assemblies dotées d'un corps
     * @param limits les bornes {@code world.trajectory.*} du serveur
     * @param degradation palier de la dégradation de la simulation (FM-21), lu à chaque tick
     * @param unloaded ce qu'une section non chargée a de vide (ADR-212 D6)
     * @param allowApi vrai si un mod peut demander le chargement de la trajectoire d'une assembly (Q3)
     * @param railPaths les voies du monde que le natif tient, par dimension puis identifiant (ADR-218 D8)
     */
    TrajectoryRuntime(MinecraftServer server, AssemblyRuntime assemblies, Limits limits, IntSupplier degradation,
            UnloadedTerrain unloaded, boolean allowApi,
            java.util.function.BiFunction<Long, Integer, dev.axion.world.RailBlockPaths.Path> railPaths) {
        this.railPaths = railPaths;
        this.allowApi = allowApi;
        this.server = server;
        this.assemblies = assemblies;
        this.limits = limits;
        this.degradation = degradation;
        this.unloaded = unloaded;
        this.applied = limits;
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

    /**
     * {@return ce qu'un véhicule a obtenu au dernier tick, ou {@code null} s'il n'avait pas droit au chargement}
     *
     * @param vehicle l'identifiant du véhicule
     */
    TrajectoryPlanner.Report report(UUID vehicle) {
        return reports.get(vehicle);
    }

    /** L'état d'une colonne tracée par l'overlay {@code trajectory} (ADR-212 D8). */
    public enum ColumnState {
        /** Tenue, son chunk est là. */
        READY,
        /** Demandée, son chunk n'est pas encore là. */
        REQUESTED,
        /** Laissée : tout ce que le couloir y traverse serait vide sans son chunk (D6). */
        VOID
    }

    /**
     * Une colonne tracée par l'overlay {@code trajectory}.
     *
     * @param x la colonne
     * @param z la colonne
     * @param state son état
     */
    public record OverlayColumn(int x, int z, ColumnState state) {}

    /**
     * {@return les colonnes du dernier plan, pour l'overlay {@code trajectory} du client intégré ; vide hors d'un serveur
     * intégré, ou sans plan} Lue d'un autre thread : la liste publiée est immuable. La lecture demande au serveur de
     * publier les plans suivants.
     *
     * @param dimension {@code <ns>:<chemin>}
     */
    public static List<OverlayColumn> overlay(String dimension) {
        overlayReadAt = System.nanoTime();
        TrajectoryRuntime runtime = current;
        if (runtime == null) {
            return List.of();
        }
        List<OverlayColumn> out = runtime.overlay.get(DimensionId.of(dimension));
        return out == null ? List.of() : out;
    }

    /** {@return ce qu'une section non chargée a de vide, au serveur (ADR-212 D6)} */
    UnloadedTerrain unloaded() {
        return unloaded;
    }

    /** {@return les colonnes laissées au dernier tick, vides par D6 ; lues par l'overlay du client intégré} */
    List<Column> emptied() {
        return emptied;
    }

    /** {@return les bornes appliquées au dernier tick, palier compris} */
    Limits applied() {
        return applied;
    }

    /**
     * {@return vrai si le serveur accorde à un mod le chargement de la trajectoire d'une assembly (ADR-212 Q3, CAP-97)}
     * Il le refuse quand le chargement est coupé ({@code 0} à une borne) ou que {@code world.trajectory.allow_api} le
     * retire aux mods.
     */
    boolean grantsApi() {
        return allowApi && !limits.off();
    }

    /** Un tick du serveur, après que les états du pas ont été appliqués aux entités. */
    void tick() {
        AuthoritativeThread.require();
        Map<Long, ServerLevel> levels = new HashMap<>();
        for (ServerLevel level : server.getAllLevels()) {
            levels.put(DimensionId.of(level.dimension().location().toString()), level);
        }
        guard();
        if (limits.off()) {
            return;
        }
        List<Course> courses = new ArrayList<>();
        List<UUID> owners = new ArrayList<>();
        assemblies.forEachBody((assembly, speed) -> {
            if (!assembly.isRemoved() && eligible(assembly)) {
                courses.add(onTrack(course(assembly), assembly));
                owners.add(assembly.getUUID());
            }
        });
        TrajectoryPlanner.Plan plan = planner.plan(courses, limits, degradation.getAsInt(), server.getTickCount(),
                column -> {
                    ServerLevel level = levels.get(column.dimension());
                    return level != null && level.getChunkSource().getChunkNow(column.x(), column.z()) != null;
                },
                // ADR-212 D6 : une colonne dont tout le couloir serait vide sans son chunk n'est pas demandée.
                (column, minY, maxY) -> unloaded.voidSpan(levels.get(column.dimension()), column.x(), column.z(),
                        minY, maxY));
        for (Column column : plan.hold()) {
            ServerLevel level = levels.get(column.dimension());
            if (level != null) {
                ChunkPos pos = new ChunkPos(column.x(), column.z());
                level.getChunkSource().addRegionTicket(TICKET, pos, 0, pos);
            }
        }
        held = plan.hold();
        emptied = plan.emptied();
        publishOverlay(levels);
        Map<UUID, TrajectoryPlanner.Report> byVehicle = new HashMap<>();
        for (int i = 0; i < owners.size(); i++) {
            byVehicle.put(owners.get(i), plan.reports().get(i));
        }
        reports = Map.copyOf(byVehicle);
        applied = plan.limits();
        TrajectoryMetrics.GLOBAL.tick(courses.size(), plan);
    }

    /** Publie le plan pour l'overlay {@code trajectory}, s'il a été lu depuis le tick précédent (R-2280). */
    private void publishOverlay(Map<Long, ServerLevel> levels) {
        long read = overlayReadAt;
        if (read == Long.MIN_VALUE || System.nanoTime() - read > OVERLAY_NANOS) {
            overlay = Map.of();
            return;
        }
        Map<Long, List<OverlayColumn>> out = new HashMap<>();
        for (Column column : held) {
            ServerLevel level = levels.get(column.dimension());
            boolean ready = level != null && level.getChunkSource().getChunkNow(column.x(), column.z()) != null;
            out.computeIfAbsent(column.dimension(), key -> new ArrayList<>()).add(new OverlayColumn(column.x(),
                    column.z(), ready ? ColumnState.READY : ColumnState.REQUESTED));
        }
        for (Column column : emptied) {
            out.computeIfAbsent(column.dimension(), key -> new ArrayList<>())
                    .add(new OverlayColumn(column.x(), column.z(), ColumnState.VOID));
        }
        out.replaceAll((key, columns) -> List.copyOf(columns));
        overlay = Map.copyOf(out);
    }

    /**
     * {@return vrai si l'assembly a droit au chargement de sa trajectoire} Un véhicule dont un joueur tient le siège
     * {@code driver} (D5), ou une assembly dont un mod l'a demandé par l'API et que le serveur l'accorde (Q3, CAP-97).
     */
    private boolean eligible(AxionEntity assembly) {
        return (assembly.declaresVehicle() && assembly.driverName() != null)
                || (allowApi && assembly.trajectoryLeased());
    }

    /**
     * Le véhicule qui devance le terrain (ADR-212 Q2, R-648) : une assembly qui atteindrait d'ici deux ticks une section
     * pleine faute de chunk s'arrête avant, son ensemble avec elle, sans choc ; son conducteur en est prévenu, et le
     * journal le dit au plus une fois par minute et par assembly.
     */
    private void guard() {
        long now = server.getTickCount();
        java.util.Set<AxionEntity> stopped = new java.util.LinkedHashSet<>();
        assemblies.forEachBody((assembly, speed) -> {
            if (assembly.isRemoved() || !(assembly.level() instanceof ServerLevel level)) {
                return;
            }
            Vec3 velocity = assembly.currentVelocity(false);
            AABB box = assembly.getBoundingBox();
            dev.axion.world.WorldTilePlanner.SectionKey wall = dev.axion.world.TerrainGuard.blocking(
                    DimensionId.of(level.dimension().location().toString()),
                    new double[] {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ},
                    velocity.x, velocity.y, velocity.z,
                    (x, y, z) -> level.getChunkSource().getChunkNow(x, z) == null
                            && unloaded.section(level, x, y, z) == dev.axion.world.UnloadedSections.Reason.SOLID);
            if (wall == null) {
                return;
            }
            stopped.add(assembly);
            AttachmentRuntime attachments = AttachmentRuntime.current();
            if (attachments != null) {
                for (UUID member : attachments.ensemble(assembly)) {
                    if (level.getEntity(member) instanceof AxionEntity other) {
                        stopped.add(other);
                    }
                }
            }
            TrajectoryMetrics.GLOBAL.unreadyStop();
            Long said = journaled.get(assembly.getUUID());
            if (said == null || now - said >= JOURNAL_TICKS) {
                journaled.put(assembly.getUUID(), now);
                LOGGER.info("ADR-212 : l'assembly {} s'arrête devant la section ({}, {}, {}) de {}, dont le chunk n'est"
                        + " pas encore là, à {} m/s", assembly.getUUID(), wall.x(), wall.y(), wall.z(),
                        level.dimension().location(), String.format(java.util.Locale.ROOT, "%.1f", velocity.length()));
            }
            net.minecraft.server.level.ServerPlayer driver = assembly.driverPlayer();
            if (driver != null) {
                driver.displayClientMessage(
                        net.minecraft.network.chat.Component.translatable("axion.trajectory.terrain_not_ready"), true);
            }
        });
        float[] zero = {0f, 0f, 0f};
        for (AxionEntity assembly : stopped) {
            assembly.imposeVelocity(zero, zero);
        }
        journaled.values().removeIf(said -> now - said >= JOURNAL_TICKS);
    }

    /**
     * La course d'un véhicule : sa pose, ses vitesses du dernier pas, et ce que son ensemble occupe, en largeur et en
     * hauteur.
     */
    static Course course(AxionEntity vehicle) {
        ServerLevel level = (ServerLevel) vehicle.level();
        double x = vehicle.getX();
        double z = vehicle.getZ();
        AABB own = vehicle.getBoundingBox();
        double y = (own.minY + own.maxY) / 2;
        double reach = reach(own, x, z);
        double halfHeight = (own.maxY - own.minY) / 2;
        AttachmentRuntime attachments = AttachmentRuntime.current();
        if (attachments != null) {
            for (UUID member : attachments.ensemble(vehicle)) {
                Entity other = level.getEntity(member);
                if (other != null) {
                    AABB box = other.getBoundingBox();
                    reach = Math.max(reach, reach(box, x, z));
                    halfHeight = Math.max(halfHeight, Math.max(Math.abs(box.maxY - y), Math.abs(box.minY - y)));
                }
            }
        }
        Vec3 velocity = vehicle.currentVelocity(false);
        boolean aboard = false;
        for (Entity passenger : vehicle.getIndirectPassengers()) {
            aboard |= passenger instanceof net.minecraft.world.entity.player.Player;
        }
        return new Course(DimensionId.of(level.dimension().location().toString()), x, y, z, velocity.x, velocity.y,
                velocity.z, vehicle.currentVelocity(true).y, reach, halfHeight, aboard);
    }

    /**
     * ADR-218 D8 : un véhicule dont un bogie roule sur une voie du monde ({@code RailNetwork} : celles des blocs et des mods)
     * suit cette voie, dans le sens de sa marche, au lieu de l'arc que sa vitesse et son lacet donnent. Une voie de modèle
     * (l'assembly qui la porte est déjà tenue) ou un véhicule à l'arrêt gardent l'arc.
     */
    private Course onTrack(Course course, AxionEntity vehicle) {
        for (dev.axion.physics.BogieReport bogie : vehicle.bogieReports()) {
            if (bogie == null || !bogie.onTrack() || bogie.track() < 0 || bogie.track() >= dev.axion.physics.ModelRailSync.TRACK_BASE) {
                continue;
            }
            dev.axion.world.RailBlockPaths.Path path = railPaths.apply(course.dimension(), bogie.track());
            double speed = Math.sqrt(course.vx() * course.vx() + course.vy() * course.vy() + course.vz() * course.vz());
            if (path == null || !(speed > 0.05)) {
                continue;
            }
            // Le sens de marche le long de la voie : la vitesse du bogie, positive vers son avant, et son avant va dans le
            // sens de la voie ou contre lui.
            int along = bogie.speed() * ((bogie.flags() & dev.axion.physics.BogieReport.FORWARD) != 0 ? 1 : -1) >= 0 ? 1 : -1;
            double[] route = dev.axion.world.TrackRoute.ahead(path, course.x(), course.y(), course.z(), along,
                    speed * applied.horizonSeconds());
            if (route != null) {
                return new Course(course.dimension(), course.x(), course.y(), course.z(), course.vx(), course.vy(),
                        course.vz(), course.yawRate(), course.reach(), course.halfHeight(), course.aboard(), route);
            }
        }
        return course;
    }

    /** {@return la demi-largeur, autour de {@code (x, z)}, du carré qui contient la boîte} */
    private static double reach(AABB box, double x, double z) {
        return Math.max(Math.max(Math.abs(box.minX - x), Math.abs(box.maxX - x)),
                Math.max(Math.abs(box.minZ - z), Math.abs(box.maxZ - z)));
    }
}
