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
import net.minecraft.server.level.ChunkHolder;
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
 * Une colonne qu'un véhicule va traverser avec un joueur à bord le reçoit un niveau plus haut (R-646, CAP-107) :
 * Minecraft n'envoie un chunk à un client que prêt à tourner, et ne donne le ticket du joueur, qui l'y mène, qu'à
 * quatre chunks à la fois pour tout le serveur ; à grande vitesse le client recevait alors le chunk après le passage de
 * l'engin. Ce ticket-là ne porte que sur le chargement : ni les entités ni les blocs n'y tournent davantage. Jusqu'à
 * {@code 100 m/s}, elle ne le reçoit qu'une fois son chunk là : il fait générer ses voisins, et la génération est commune à
 * tous les engins (amendement A389).
 * La construction des tuiles, elle, ne charge toujours rien (R-640) : elle bâtit la section quand le chunk est là.
 * Seul {@code dev.axion.forge} touche Forge et Minecraft (R-401). Sur le thread du serveur seul.
 */
public final class TrajectoryRuntime {

    /** La durée de vie d'un ticket non renouvelé, en ticks : celle d'un ticket d'ensemble (ADR-171 Q9). */
    static final int TICKET_TICKS = 40;

    private static final TicketType<ChunkPos> TICKET =
            TicketType.create("axion_trajectoire", Comparator.comparingLong(ChunkPos::toLong), TICKET_TICKS);

    /**
     * Les tâches de chunks en attente à partir desquelles une dimension ne reçoit plus qu'une colonne neuve par tick : de quoi
     * occuper à peu près un tick, une lecture de chunk prenant un peu moins d'une milliseconde au thread du serveur.
     */
    static final int BUSY_TASKS = 64;

    /** Le niveau d'un chunk complet, celui d'un ticket de rayon 0. */
    private static final int FULL_LEVEL = 33;

    /** Le niveau où Minecraft envoie un chunk à ses joueurs : complet, ses huit voisins complets aussi. */
    static final int SENT_LEVEL = FULL_LEVEL - 1;

    /** Le niveau où Minecraft peut faire tourner les entités d'un chunk : ses voisins complets à deux chunks. */
    static final int ENTITY_LEVEL = FULL_LEVEL - 2;

    /**
     * Le niveau des colonnes où l'engin passera lui-même : deux de mieux qu'{@link #ENTITY_LEVEL}. Ses vingt-quatre voisins sont
     * alors demandés à ce niveau-là, donc devant la vue des joueurs dans la file de Minecraft, qui trie par niveau ; sans quoi le
     * chunk de l'engin les attend. Le ticket ne pose que le chargement : rien ne tourne de plus.
     */
    static final int CROSSED_LEVEL = ENTITY_LEVEL - 2;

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

    /**
     * Les véhicules tenus devant un chunk où le monde ne les suivrait pas encore (R-649), avec les vitesses qu'ils avaient, eux
     * et leur ensemble. Des identifiants, non des entités : un monde fermé ne se retient pas.
     */
    private final Map<UUID, Hold> kept = new HashMap<>();

    /** Les vitesses d'une assembly au moment où elle a été tenue. */
    private record Kept(UUID assembly, Vec3 linear, Vec3 angular) {}

    /**
     * Un véhicule tenu et son ensemble.
     *
     * @param group leurs vitesses, le véhicule d'abord
     * @param giveBack vrai si elles leur sont rendues ; faux quand R-648 l'arrêtait aussi, qui ne les rend pas
     */
    private record Hold(List<Kept> group, boolean giveBack) {}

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
                Hold hold = kept.get(assembly.getUUID());
                // Tenu (R-649), il demande la course qu'il reprendra, non celle de son arrêt.
                Kept own = hold == null ? null : hold.group().get(0);
                courses.add(onTrack(own == null ? course(assembly) : course(assembly, own.linear(), own.angular().y),
                        assembly));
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
                        minY, maxY),
                (column, crossed) -> promoted(levels.get(column.dimension()), column, crossed),
                dimension -> {
                    ServerLevel level = levels.get(dimension);
                    return level != null && level.getChunkSource().getPendingTasksCount() >= BUSY_TASKS;
                });
        for (Column column : plan.hold()) {
            ServerLevel level = levels.get(column.dimension());
            if (level != null) {
                ChunkPos pos = new ChunkPos(column.x(), column.z());
                TrajectoryPlanner.Stage stage = plan.stage(column,
                        level.getChunkSource().getChunkNow(column.x(), column.z()) != null);
                if (stage != TrajectoryPlanner.Stage.FULL) {
                    // Le chargement seul : un ticket de région y ferait aussi tourner blocs et entités, loin des joueurs. Le
                    // chunk où un engin rapide sera est promu d'avance : sans quoi il n'y tourne pas à son arrivée, et ses
                    // entrées attendent dans la file de son siège.
                    level.getChunkSource().chunkMap.getDistanceManager().addTicket(TICKET, pos,
                            stage == TrajectoryPlanner.Stage.CROSSED ? CROSSED_LEVEL : SENT_LEVEL, pos);
                } else {
                    level.getChunkSource().addRegionTicket(TICKET, pos, 0, pos);
                }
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

    /**
     * {@return vrai si le chunk d'une colonne est prêt pour le joueur à bord : Minecraft peut le lui envoyer, et là où l'engin
     * passera lui-même, il y suit les entités}
     */
    private static boolean promoted(ServerLevel level, Column column, boolean crossed) {
        long pos = ChunkPos.asLong(column.x(), column.z());
        if (crossed) {
            return level.areEntitiesLoaded(pos);
        }
        ChunkHolder holder = level.getChunkSource().chunkMap.getVisibleChunkIfPresent(pos);
        return holder != null && holder.getTickingChunk() != null;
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
     * {@return les places, dans un monde, des assemblies dont un mod a demandé le chargement de la trajectoire et que le
     * serveur l'accorde (CAP-97)} Un engin sans pilote est son propre observateur (R-612) : sans cela, il s'endormait en
     * vol au-delà du rayon de simulation du dernier joueur, sa route chargée devant lui.
     *
     * @param level le monde
     */
    List<double[]> selfObservers(ServerLevel level) {
        List<double[]> out = new ArrayList<>();
        if (grantsApi()) {
            assemblies.forEachBody((assembly, speed) -> {
                if (!assembly.isRemoved() && assembly.level() == level && assembly.trajectoryLeased()) {
                    out.add(new double[] {assembly.getX(), assembly.getY(), assembly.getZ()});
                }
            });
        }
        return out;
    }

    /**
     * Le véhicule qui devance le terrain (ADR-212 Q2, R-648) : une assembly qui atteindrait d'ici deux ticks une section
     * pleine faute de chunk s'arrête avant, son ensemble avec elle, sans choc ; son état le dit aux clients (ADR-240 D10), et le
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
            Vec3 pace = pace(assembly, level, velocity);
            AABB box = assembly.getBoundingBox();
            dev.axion.world.WorldTilePlanner.SectionKey wall = dev.axion.world.TerrainGuard.blocking(
                    DimensionId.of(level.dimension().location().toString()),
                    new double[] {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ},
                    pace.x, pace.y, pace.z,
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
        });
        for (AxionEntity assembly : stopped) {
            assembly.imposeVelocity(ZERO, ZERO);
        }
        holdWhereFollowed(stopped, now);
        journaled.values().removeIf(said -> now - said >= JOURNAL_TICKS);
    }

    /**
     * Tient un véhicule piloté, et son ensemble, tant que le chunk où sa place va entrer ne peut pas suivre une entité
     * (R-649) : Minecraft le cacherait, son corps serait retiré, sa trajectoire ne serait plus demandée, et le chunk, faute de
     * ticket, se déchargerait en l'emportant et en faisant descendre son joueur. Ses vitesses lui sont rendues quand le chunk
     * est prêt, sauf si R-648 l'arrêtait aussi devant une section pleine : il est alors tenu de même, sans quoi son conducteur, qui
     * garde la pédale, y entrerait par à-coups, mais il repart de l'arrêt, comme R-648 le veut. Une vitesse qu'un mod impose pendant
     * l'attente ne la rompt pas : c'est la course à reprendre (amendement A391).
     */
    private void holdWhereFollowed(java.util.Set<AxionEntity> stopped, long now) {
        java.util.Set<UUID> alive = new java.util.HashSet<>();
        java.util.Set<UUID> inHold = new java.util.HashSet<>();
        assemblies.forEachBody((assembly, speed) -> {
            if (assembly.isRemoved() || !(assembly.level() instanceof ServerLevel level)) {
                return;
            }
            UUID id = assembly.getUUID();
            Hold before = kept.get(id);
            if (before == null && (inHold.contains(id) || !eligible(assembly))) {
                return;
            }
            alive.add(id);
            Hold hold = before != null ? asked(before, level) : new Hold(velocities(assembly, level), !stopped.contains(assembly));
            boolean blocked = eligible(assembly) && hold.group().stream().anyMatch(member -> {
                if (!(level.getEntity(member.assembly()) instanceof AxionEntity entity)) {
                    return false;
                }
                Vec3 pace = pace(entity, level, member.linear());
                return dev.axion.world.TerrainGuard.leavesFollowed(entity.getX(), entity.getZ(), pace.x, pace.z,
                        (x, z) -> follows(level, x, z));
            });
            if (!blocked) {
                if (before != null) {
                    kept.remove(id);
                    if (hold.giveBack()) {
                        impose(level, hold.group(), true);
                    }
                }
                return;
            }
            kept.put(id, hold);
            hold.group().forEach(member -> inHold.add(member.assembly()));
            impose(level, hold.group(), false);
            TrajectoryMetrics.GLOBAL.followHold();
            if (before == null && journaled.putIfAbsent(id, now) == null) {
                LOGGER.info("R-649 : l'assembly {} est tenue en ({}, {}) de {} : le chunk devant elle ne suit pas encore"
                        + " d'entité ; elle allait à {} m/s", id, assembly.getBlockX(), assembly.getBlockZ(),
                        level.dimension().location(),
                        String.format(java.util.Locale.ROOT, "%.1f", hold.group().get(0).linear().length()));
            }
        });
        kept.keySet().retainAll(alive);
        // ADR-240 D10 : l'état de chacune le dit, à son conducteur et au monde prédit.
        assemblies.forEachBody((assembly, speed) ->
                assembly.setHeldByTerrain(inHold.contains(assembly.getUUID()) || stopped.contains(assembly)));
    }

    /**
     * {@return jusqu'où le terrain devant l'assembly est prêt, sur {@code horizon} blocs (CAP-130)} Le test est celui de R-649 :
     * {@link #follows}, par la même marche, {@link dev.axion.world.TerrainGuard#firstUnfollowed}, que celle qui retient l'engin ;
     * rien n'est retenu ni ralenti. Le groupe lu est l'ensemble que R-649 tient ensemble, à ses vitesses d'avant l'attente quand il
     * est tenu, non à l'arrêt où il l'est. Sur le thread du serveur seul.
     *
     * @param assembly l'assembly lue, côté serveur
     * @param horizon la portée, en blocs, dans ]0 ; {@value dev.axion.api.assembly.Assembly#MAX_TERRAIN_HORIZON}]
     */
    dev.axion.api.assembly.TerrainAhead terrainAhead(AxionEntity assembly, double horizon) {
        AuthoritativeThread.require();
        ServerLevel level = (ServerLevel) assembly.level();
        List<Kept> group = null;
        for (Hold hold : kept.values()) {
            for (Kept member : hold.group()) {
                if (member.assembly().equals(assembly.getUUID())) {
                    group = hold.group();
                }
            }
        }
        if (group == null) {
            group = velocities(assembly, level);
        }
        List<double[]> members = new ArrayList<>(group.size());
        for (Kept member : group) {
            if (level.getEntity(member.assembly()) instanceof AxionEntity entity) {
                members.add(new double[] {entity.getX(), entity.getZ(), member.linear().x, member.linear().z});
            }
        }
        java.util.OptionalDouble blocked =
                dev.axion.world.TerrainGuard.unreadyDistance(horizon, members, (x, z) -> follows(level, x, z));
        return blocked.isPresent() ? new dev.axion.api.assembly.TerrainAhead(horizon, blocked.getAsDouble(), false)
                : new dev.axion.api.assembly.TerrainAhead(horizon, horizon, true);
    }

    /** {@return vrai si le monde suit une entité dans ce chunk : il est complet et ses entités sont chargées} */
    private static boolean follows(ServerLevel level, int x, int z) {
        return level.getChunkSource().getChunkNow(x, z) != null && level.areEntitiesLoaded(ChunkPos.asLong(x, z));
    }

    /** {@return les vitesses d'un véhicule, le premier, puis de chaque autre membre de son ensemble} */
    private static List<Kept> velocities(AxionEntity vehicle, ServerLevel level) {
        List<Kept> out = new ArrayList<>();
        out.add(new Kept(vehicle.getUUID(), vehicle.currentVelocity(false), vehicle.currentVelocity(true)));
        AttachmentRuntime attachments = AttachmentRuntime.current();
        if (attachments != null) {
            for (UUID member : attachments.ensemble(vehicle)) {
                if (!member.equals(vehicle.getUUID()) && level.getEntity(member) instanceof AxionEntity other) {
                    out.add(new Kept(member, other.currentVelocity(false), other.currentVelocity(true)));
                }
            }
        }
        return out;
    }

    /** {@return l'attente, ses vitesses remplacées par celles qu'un mod a demandées depuis (A391)} */
    private static Hold asked(Hold hold, ServerLevel level) {
        List<Kept> group = new ArrayList<>(hold.group().size());
        boolean giveBack = hold.giveBack();
        for (Kept member : hold.group()) {
            float[][] refused = level.getEntity(member.assembly()) instanceof AxionEntity entity
                    ? entity.takeRefusedVelocity() : null;
            if (refused == null) {
                group.add(member);
                continue;
            }
            float[] kept = floats(member.linear());
            float[] linear = dev.axion.world.ImposedVelocity.linear(kept, refused[0]);
            // linear() rend kept lui-même quand la demande ne compte pas : l'identité des tableaux fait la différence. Une
            // vitesse seulement verticale (tableau neuf) rend la course quand elle était rendue ; quand R-648 arrêtait
            // aussi l'engin, seule une demande qui avance la rend, comme avant : l'engin repart de l'arrêt, pas de sa course.
            giveBack |= linear != kept && (hold.giveBack() || dev.axion.world.ImposedVelocity.advances(refused[0]));
            group.add(new Kept(member.assembly(), vector(linear),
                    vector(dev.axion.world.ImposedVelocity.angular(floats(member.angular()), refused[1]))));
        }
        return new Hold(List.copyOf(group), giveBack);
    }

    /** Impose à un groupe ses vitesses gardées, ou l'arrêt. */
    private static void impose(ServerLevel level, List<Kept> group, boolean back) {
        for (Kept member : group) {
            if (level.getEntity(member.assembly()) instanceof AxionEntity entity) {
                if (back) {
                    entity.giveBackVelocity(floats(member.linear()), floats(member.angular()));
                } else {
                    entity.holdVelocity();
                }
            }
        }
    }

    private static final float[] ZERO = {0f, 0f, 0f};

    private static float[] floats(Vec3 v) {
        return new float[] {(float) v.x, (float) v.y, (float) v.z};
    }

    private static Vec3 vector(float[] v) {
        return new Vec3(v[0], v[1], v[2]);
    }

    /**
     * {@return l'allure d'une assembly à cette vitesse, en blocs par seconde} ({@link dev.axion.world.BlockPace}, amendement
     * A420) L'échelle est celle que le natif a appliquée au dernier tick à son ensemble (ADR-207 D5) ; la verticale ne se
     * divise que si le réglage de chaque membre porte sur les trois axes.
     */
    private static Vec3 pace(AxionEntity assembly, ServerLevel level, Vec3 velocity) {
        double scale = assembly.distanceScale();
        if (!(scale > 1)) {
            return velocity;
        }
        boolean vertical = scalesHeight(assembly, level);
        AttachmentRuntime attachments = AttachmentRuntime.current();
        if (vertical && attachments != null) {
            for (UUID member : attachments.ensemble(assembly)) {
                vertical &= !(level.getEntity(member) instanceof AxionEntity other) || scalesHeight(other, level);
            }
        }
        double[] pace = dev.axion.world.BlockPace.of(velocity.x, velocity.y, velocity.z, scale, vertical);
        return new Vec3(pace[0], pace[1], pace[2]);
    }

    /** {@return vrai si l'échelle qui vaut pour cette assembly, la sienne ou celle de sa dimension, divise aussi la verticale} */
    private static boolean scalesHeight(AxionEntity assembly, ServerLevel level) {
        return assembly.ownDistanceScale()
                .orElseGet(() -> dev.axion.api.AxionApi.get().physics().distanceScale(level).scale())
                .axes() == dev.axion.api.physics.DistanceScale.Axes.ALL;
    }

    /** La course d'un véhicule à ses vitesses du dernier pas. */
    static Course course(AxionEntity vehicle) {
        return course(vehicle, vehicle.currentVelocity(false), vehicle.currentVelocity(true).y);
    }

    /**
     * La course d'un véhicule : sa pose, son allure aux vitesses données, et ce que son ensemble occupe, en largeur et en
     * hauteur.
     */
    private static Course course(AxionEntity vehicle, Vec3 velocity, double yawRate) {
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
        boolean aboard = false;
        for (Entity passenger : vehicle.getIndirectPassengers()) {
            aboard |= passenger instanceof net.minecraft.world.entity.player.Player;
        }
        Vec3 pace = pace(vehicle, level, velocity);
        return new Course(DimensionId.of(level.dimension().location().toString()), x, y, z, pace.x, pace.y, pace.z,
                yawRate, reach, halfHeight, aboard, null, !aboard);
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
                        course.vz(), course.yawRate(), course.reach(), course.halfHeight(), course.aboard(), route, course.alone());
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
