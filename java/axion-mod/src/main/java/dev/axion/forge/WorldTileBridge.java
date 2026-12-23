package dev.axion.forge;

import dev.axion.diag.WorldTileMetrics;
import dev.axion.physics.SimCommandProvider;
import dev.axion.physics.SimCommandStream;
import dev.axion.physics.SimulationTrace;
import dev.axion.world.BlockMaterials;
import dev.axion.world.DimensionId;
import dev.axion.world.WorldCollisionSource;
import dev.axion.world.WorldTileGeometry;
import dev.axion.world.WorldTilePlanner;
import dev.axion.world.WorldTilePlanner.Footprint;
import dev.axion.world.WorldTilePlanner.SectionKey;
import dev.axion.world.WorldTileService;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.VanillaGameEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Pont Forge du fournisseur de collision du monde (C-38 T3e) : relie le cycle de simulation
 * ({@link SimCommandProvider}) au monde de Minecraft.
 *
 * <p>Chaque tick, il rassemble les {@link AxionEntity} — la section qui abrite chacune, l'emprise
 * de son corps (R-702) et sa vitesse —, laisse {@link WorldTileService} en déduire les tuiles à
 * poser/retirer (autour d'elles, à {@code world.tile_radius}, amorti à
 * {@code world.tiles_per_tick}, ce que leurs corps occupent en tête), et rend le flux de
 * commandes {@code SIM_IN} correspondant ; les tuiles du tick vont à la trace de la simulation
 * (C-71). Il écoute aussi les changements de bloc et les chargements de chunk pour invalider les
 * sections concernées.
 *
 * <p>Le bus d'événements de Forge est commun au client et au serveur : un client intégré publie
 * aussi {@code ChunkEvent.Load} pour ses propres chunks, sur son thread de rendu. Seuls les
 * événements d'un {@link ServerLevel} comptent, et ils n'atteignent la file des tuiles — qui
 * n'appartient qu'au thread du serveur — qu'au tick suivant, par une file d'entrée partagée.
 *
 * <p>Seul {@code dev.axion.forge} touche Forge (R-401) ; la décision et l'encodage vivent
 * dans {@code dev.axion.world} (logique pure, testée).
 */
public final class WorldTileBridge implements SimCommandProvider {

    /** Destination des tuiles posées et retirées à chaque tick : la trace de la simulation. */
    @FunctionalInterface
    public interface TileTrace {

        /**
         * @param tick numéro du tick
         * @param tiles sections posées et retirées, dans l'ordre de leurs commandes
         * @param pending sections encore en file après ce tick
         */
        void tiles(long tick, List<SimulationTrace.Tile> tiles, int pending);
    }

    private final MinecraftServer server;
    private final AssemblyRuntime assemblies;
    private final TileTrace trace;
    private final WorldTileService service;
    /** Les densités des fluides (ADR-213 D3) ; à chaque changement, les tuiles tenues se relisent. */
    private final dev.axion.physics.FluidDensityTable fluidDensities;
    private int fluidDensityVersion;
    /** Le terrain des dimensions (ADR-212 D6) ; à chaque changement, les tuiles tenues se relisent. */
    private final java.util.function.LongSupplier terrainVersion;
    private long seenTerrainVersion;

    /**
     * Sections invalidées par les événements, en attente du tick. Un événement peut venir d'un
     * autre thread que celui du serveur ; la file des tuiles, non partagée, n'en reçoit le contenu
     * que dans {@link #commandsForTick}. Une section déjà en attente n'y entre pas deux fois : les
     * mises à jour de voisins se comptent par milliers sur un serveur chargé.
     */
    private final Queue<SectionKey> invalidated = new ConcurrentLinkedQueue<>();

    private final Set<SectionKey> awaiting = ConcurrentHashMap.newKeySet();

    /** Game events d'un bloc qui change sans avertir ses voisins : une porte, une trappe, un levier. */
    private static final Set<GameEvent> BLOCK_GAME_EVENTS = Set.of(
            GameEvent.BLOCK_ACTIVATE,
            GameEvent.BLOCK_ATTACH,
            GameEvent.BLOCK_CHANGE,
            GameEvent.BLOCK_CLOSE,
            GameEvent.BLOCK_DEACTIVATE,
            GameEvent.BLOCK_DESTROY,
            GameEvent.BLOCK_DETACH,
            GameEvent.BLOCK_OPEN,
            GameEvent.BLOCK_PLACE,
            GameEvent.FLUID_PICKUP,
            GameEvent.FLUID_PLACE);

    /**
     * @param server serveur courant, source des niveaux et des entités
     * @param materials mappage bloc → matériau courant (R-643, ADR-145), lu à chaque tuile
     * @param tileRadius {@code world.tile_radius}
     * @param tilesPerTick {@code world.tiles_per_tick}
     * @param assemblies assemblies dotées d'un corps, et leur vitesse
     * @param trace destination des tuiles de chaque tick
     * @param fluidDensities densités réglées des fluides (ADR-213 D3)
     * @param unloaded ce qu'une section non chargée a de vide (ADR-212 D6)
     * @param terrainVersion le numéro du réglage du terrain des dimensions, qui change avec lui
     */
    public WorldTileBridge(
            MinecraftServer server,
            Supplier<BlockMaterials> materials,
            ToIntFunction<String> materialIndex,
            int tileRadius,
            int tilesPerTick,
            AssemblyRuntime assemblies,
            TileTrace trace,
            dev.axion.physics.FluidDensityTable fluidDensities,
            UnloadedTerrain unloaded,
            java.util.function.LongSupplier terrainVersion) {
        this.server = server;
        this.terrainVersion = terrainVersion;
        this.seenTerrainVersion = terrainVersion.getAsLong();
        this.fluidDensities = fluidDensities;
        this.fluidDensityVersion = fluidDensities.version();
        this.assemblies = assemblies;
        this.trace = trace;
        WorldTilePlanner planner = new WorldTilePlanner(tileRadius, tilesPerTick);
        WorldCollisionSource source =
                new ForgeWorldCollisionSource(this::levelForId, materials, materialIndex, fluidDensities, () -> unloaded);
        this.service = new WorldTileService(planner, source);
        RailOverlay.publishServer(service.rails());
        MinecraftForge.EVENT_BUS.register(this);
    }

    /**
     * Aucune tuile tenue ni en file : les invalidations en attente ne désignent alors rien — une tuile désirée plus tard
     * se lit entière —, elles se vident ici plutôt que de s'amonceler.
     */
    @Override
    public boolean quiet() {
        if (service.loadedCount() != 0 || service.pendingCount() != 0) {
            return false;
        }
        for (SectionKey key = invalidated.poll(); key != null; key = invalidated.poll()) {
            awaiting.remove(key);
        }
        return true;
    }

    @Override
    public SimCommandStream commandsForTick(long tick) {
        for (SectionKey key = invalidated.poll(); key != null; key = invalidated.poll()) {
            awaiting.remove(key);
            service.invalidate(key);
        }
        // ADR-213 D3 : la densité d'un fluide a changé ; les volumes tenus la portent, ils se relisent.
        int densities = fluidDensities.version();
        if (densities != fluidDensityVersion) {
            fluidDensityVersion = densities;
            service.invalidateHeld();
        }
        // ADR-212 D6 : une dimension déclarée sans terrain, ou qui ne l'est plus ; les sections tenues se relisent.
        long terrains = terrainVersion.getAsLong();
        if (terrains != seenTerrainVersion) {
            seenTerrainVersion = terrains;
            service.invalidateHeld();
        }
        Map<AxionEntity, Double> speeds = new IdentityHashMap<>();
        assemblies.forEachBody(speeds::put);
        List<Footprint> bodies = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            long dim = DimensionId.of(level.dimension().location().toString());
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof AxionEntity assembly) {
                    bodies.add(footprint(dim, assembly, speeds.getOrDefault(assembly, 0.0)));
                }
            }
        }
        long start = System.nanoTime();
        SimCommandStream stream = service.tick(bodies);
        long nanos = System.nanoTime() - start;
        // R-500 : opérations, replis, mémoire et durée de C-38, à chaque tick.
        WorldTileMetrics.GLOBAL.tick(
                service.lastTiles(), service.lastUnchanged(), service.pendingCount(), service.loadedCount(), nanos);
        trace.tiles(tick, service.lastTiles(), service.pendingCount());
        return stream;
    }

    /**
     * {@return la voie du monde que le natif tient sous cet identifiant, {@code null} si aucune} Pour le chemin d'un véhicule
     * sur une voie, que la trajectoire suit (ADR-218 D8).
     *
     * @param dimension la clé native de la dimension
     * @param id l'identifiant de la voie
     */
    dev.axion.world.RailBlockPaths.Path railPath(long dimension, int id) {
        return service.rails().track(dimension, id);
    }

    /**
     * {@return vrai si l'assembly trouve au natif, à jour, les tuiles de ce qu'elle occupe en tête} Lu après les tuiles
     * du tick : le pont passe avant les assemblies, et ses tuiles précèdent leurs créations dans le flux.
     */
    public boolean groundReady(AxionEntity assembly) {
        long dim = DimensionId.of(assembly.level().dimension().location().toString());
        return service.ready(footprint(dim, assembly, 0.0));
    }

    /** Ce qu'une assembly occupe : la section qui l'abrite, l'emprise de son corps (R-702) et sa vitesse. */
    private static Footprint footprint(long dim, AxionEntity assembly, double speed) {
        BlockPos pos = assembly.blockPosition();
        SectionKey host =
                new SectionKey(
                        dim,
                        WorldTileGeometry.sectionOfBlock(pos.getX()),
                        WorldTileGeometry.sectionOfBlock(pos.getY()),
                        WorldTileGeometry.sectionOfBlock(pos.getZ()));
        // L'emprise du corps, ou la hitbox provisoire avant son premier état.
        AABB box = assembly.getBoundingBox();
        return new Footprint(host, new double[] {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ}, speed);
    }

    /** Résout une clé de dimension en son {@code ServerLevel}, ou {@code null}. */
    private ServerLevel levelForId(long dim) {
        for (ServerLevel level : server.getAllLevels()) {
            if (DimensionId.of(level.dimension().location().toString()) == dim) {
                return level;
            }
        }
        return null;
    }

    /**
     * Un bloc changé invalide la section qui le contient, et celle du bloc qu'il surmonte : un bloc couvrant lui donne
     * son matériau (ADR-180 D3).
     */
    private void invalidateBlock(ServerLevel level, BlockPos pos) {
        long dim = DimensionId.of(level.dimension().location().toString());
        for (int y : new int[] {pos.getY(), pos.getY() - 1}) {
            enqueue(new SectionKey(
                    dim,
                    WorldTileGeometry.sectionOfBlock(pos.getX()),
                    WorldTileGeometry.sectionOfBlock(y),
                    WorldTileGeometry.sectionOfBlock(pos.getZ())));
        }
    }

    /** Met une section en attente du tick, une seule fois tant qu'elle y est. */
    private void enqueue(SectionKey key) {
        if (awaiting.add(key)) {
            invalidated.add(key);
        }
    }

    /**
     * Un bloc changé invalide sa section et celles de ses six voisins : la forme d'un voisin — une
     * barrière qui se raccorde, l'autre moitié d'une porte — change avec lui, sans événement à elle.
     */
    private void invalidateAround(ServerLevel level, BlockPos pos) {
        invalidateBlock(level, pos);
        for (Direction direction : Direction.values()) {
            invalidateBlock(level, pos.relative(direction));
        }
    }

    /** Casse d'un bloc du serveur : invalidation de sa section. */
    @SubscribeEvent
    public void onBlockBreak(BlockEvent.BreakEvent event) {
        if (event.getLevel() instanceof ServerLevel level) {
            invalidateBlock(level, event.getPos());
        }
    }

    /** Pose d'un bloc du serveur : invalidation de sa section. */
    @SubscribeEvent
    public void onBlockPlace(BlockEvent.EntityPlaceEvent event) {
        if (event.getLevel() instanceof ServerLevel level) {
            invalidateBlock(level, event.getPos());
        }
    }

    /**
     * Un bloc du serveur qui avertit ses voisins (fiche 5.30, étape 4) : le chemin de presque tout
     * changement du monde — commandes, redstone, pistons, fluides, pose d'un gabarit de structure.
     * Casse et pose par une entité ne couvrent pas ces cas ; sans lui, la simulation gardait
     * l'ancien monde — un cube restait sur un pilier retiré par {@code /setblock}.
     */
    @SubscribeEvent
    public void onNeighborNotify(BlockEvent.NeighborNotifyEvent event) {
        if (event.getLevel() instanceof ServerLevel level) {
            invalidateAround(level, event.getPos());
        }
    }

    /**
     * Ce qui change sans avertir ses voisins — une porte ouverte par un joueur, une trappe, un
     * levier — émet un game event de bloc : il invalide sa section, comme une mise à jour de voisin.
     */
    @SubscribeEvent
    public void onGameEvent(VanillaGameEvent event) {
        if (event.getLevel() instanceof ServerLevel level && BLOCK_GAME_EVENTS.contains(event.getVanillaEvent())) {
            invalidateAround(level, BlockPos.containing(event.getEventPosition()));
        }
    }

    /**
     * Chargement d'un chunk du serveur : invalidation de sa colonne de sections. Une section
     * rendue « pleine et solide » faute de chunk (R-640) doit se reconstruire une fois le chunk
     * là. Ceux que charge un client intégré ne disent rien du monde du serveur : reçus sur son
     * thread de rendu, ils avaient corrompu la file des tuiles, dont cinq sections étaient
     * reconstruites à chaque tick sans jamais en sortir (essai du 2026-10-06).
     */
    @SubscribeEvent
    public void onChunkLoad(ChunkEvent.Load event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        long dim = DimensionId.of(level.dimension().location().toString());
        int cx = event.getChunk().getPos().x;
        int cz = event.getChunk().getPos().z;
        for (int cy = level.getMinSection(); cy < level.getMaxSection(); cy++) {
            enqueue(new SectionKey(dim, cx, cy, cz));
        }
    }

    /** Se désabonne du bus d'événements (arrêt du serveur). */
    public void close() {
        RailOverlay.publishServer(null);
        MinecraftForge.EVENT_BUS.unregister(this);
    }
}
