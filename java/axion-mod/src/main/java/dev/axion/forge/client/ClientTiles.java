package dev.axion.forge.client;

import dev.axion.forge.AxionEntity;
import dev.axion.forge.ForgeWorldCollisionSource;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.physics.SimCommandStream;
import dev.axion.world.DimensionId;
import dev.axion.world.WorldTileGeometry;
import dev.axion.world.WorldTilePlanner;
import dev.axion.world.WorldTilePlanner.Footprint;
import dev.axion.world.WorldTilePlanner.SectionKey;
import dev.axion.world.WorldTileService;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.AABB;

/**
 * Les tuiles de blocs du monde prédit (ADR-168 D1) : celles du niveau du client autour du véhicule conduit, coupées
 * par le découpage du serveur ({@link ForgeWorldCollisionSource}) et planifiées comme les siennes
 * ({@link WorldTilePlanner}, {@code world.tile_radius}, {@code world.tiles_per_tick}).
 *
 * <p>Le client ne voit pas les événements de blocs du serveur : les sections que le véhicule touche se recoupent à
 * intervalle régulier, et une section dont l'empreinte n'a pas changé ne repart pas au natif. Un bloc changé entre
 * deux recoupes rend la prédiction fausse un instant, ce que la correction suivante rattrape.
 *
 * <p>Le pas où le véhicule naît porte toutes les tuiles qu'il occupe, au-delà de {@code world.tiles_per_tick} s'il le
 * faut. Le monde prédit ne s'ouvre pas, et se ferme, quand le véhicule touche une section dont le client n'a pas le chunk
 * ({@link #blind}) : elle serait pleine (R-640), et le véhicule en serait expulsé. Loin au-dessus du sol des chunks voisins,
 * une telle section est vide (R-647, amendement A414) : un chunk en retard n'arrête pas un avion.
 *
 * <p>Thread du client seul. Une instance par monde prédit : elle naît vide, comme lui.
 */
final class ClientTiles {

    /** Ticks entre deux recoupes des sections que le véhicule touche. */
    static final int RECUT_TICKS = 20;

    /** Marge autour de l'emprise du véhicule, en blocs, des sections recoupées. */
    private static final double RECUT_MARGIN = 2.0;

    private final ClientLevel level;
    private final long dimension;
    private final WorldTileService service;
    /** Les densités des fluides que le serveur a annoncées (ADR-213 D3), et leur version vue. */
    private final dev.axion.physics.FluidDensityTable fluidDensities;
    private int fluidDensityVersion;
    /** Le terrain que le serveur a annoncé (ADR-212 D7), et sa version vue. */
    private final dev.axion.world.TerrainTable terrains;
    private long terrainVersion;
    /** Ce qu'une section sans son chunk a de vide pour ce client (R-647). */
    private final dev.axion.forge.UnloadedTerrain unloaded;
    private int ticks;
    /** Vrai une fois les premières tuiles parties : celles du pas où le véhicule naît. */
    private boolean born;

    ClientTiles(ClientLevel level, AxionRuntime runtime) {
        this.level = level;
        this.dimension = DimensionId.of(level.dimension().location().toString());
        dev.axion.config.AxionConfig config = runtime.outcome().config();
        int radius = (int) config.getInt("world.tile_radius");
        WorldTilePlanner planner = new WorldTilePlanner(radius, (int) config.getInt("world.tiles_per_tick"));
        this.fluidDensities = runtime.clientFluidDensities();
        this.fluidDensityVersion = fluidDensities.version();
        this.terrains = runtime.clientTerrains();
        this.terrainVersion = terrains.version();
        // ADR-212 D7 et A414 : les trois cas du vol sans terrain ; sans générateur, le sol s'estime par les chunks voisins.
        this.unloaded = dev.axion.forge.UnloadedTerrain.ofClient(terrains::none, radius + 1);
        this.service = new WorldTileService(planner, new ForgeWorldCollisionSource(
                id -> id == dimension ? level : null, runtime::blockMaterials, runtime::physicsMaterialIndex,
                fluidDensities, () -> unloaded));
    }

    /** {@return les voies que ce client construit pour prédire (ADR-218 D9)} */
    dev.axion.world.RailNetwork rails() {
        return service.rails();
    }

    /** {@return la dimension du niveau} */
    long dimension() {
        return dimension;
    }

    /**
     * Les tuiles de ce pas, autour du véhicule à sa pose prédite.
     *
     * @param vehicle le véhicule conduit
     * @param x sa position prédite
     * @param y sa position prédite
     * @param z sa position prédite
     * @param speed sa vitesse, en m/s
     * @return les constructions et les retraits de tuiles
     */
    SimCommandStream tick(AxionEntity vehicle, double x, double y, double z, double speed) {
        AABB here = boxAt(vehicle, x, y, z);
        // ADR-213 D3 : le serveur a annoncé d'autres densités ; les volumes tenus se relisent, comme au serveur.
        int densities = fluidDensities.version();
        if (densities != fluidDensityVersion) {
            fluidDensityVersion = densities;
            service.invalidateHeld();
        }
        long terrain = terrains.version();
        if (terrain != terrainVersion) {
            terrainVersion = terrain;
            service.invalidateHeld();
        }
        if (++ticks % RECUT_TICKS == 0) {
            recut(here.inflate(RECUT_MARGIN));
            unloaded.forgetHeights();
        }
        Footprint body = footprint(x, y, z, here, speed);
        if (!born) {
            born = true;
            return service.tickUntilReady(body);
        }
        return service.tick(List.of(body));
    }

    /**
     * {@return vrai si l'assembly, à l'état que le serveur lui donne, touche une section dont le client n'a pas le chunk,
     * ou en touchera une d'ici {@code seconds} et les deux ticks que ses tuiles devancent} C'est la course que le rejeu
     * parcourt jusqu'au présent du client, regardée jusqu'au bout (amendement A414).
     *
     * @param assembly le véhicule, ou un membre de son ensemble
     * @param position sa position au serveur
     * @param velocity sa vitesse au serveur, en m/s
     * @param seconds la course à couvrir
     */
    boolean blind(AxionEntity assembly, double[] position, float[] velocity, double seconds) {
        AABB here = boxAt(assembly, position[0], position[1], position[2]);
        double ahead = seconds + WorldTilePlanner.LOOKAHEAD_SECONDS;
        // A420 : la course se compte en blocs. Le client ne sait pas si l'échelle porte sur la verticale : il la garde entière.
        double[] pace = dev.axion.world.BlockPace.of(velocity[0], velocity[1], velocity[2], assembly.distanceScale(), false);
        return service.blindAlong(footprint(position[0], position[1], position[2], here, 0.0),
                pace[0] * ahead, pace[1] * ahead, pace[2] * ahead);
    }

    private static AABB boxAt(AxionEntity assembly, double x, double y, double z) {
        return assembly.getBoundingBox().move(x - assembly.getX(), y - assembly.getY(), z - assembly.getZ());
    }

    private Footprint footprint(double x, double y, double z, AABB box, double speed) {
        SectionKey host = new SectionKey(dimension, WorldTileGeometry.sectionOfWorld(x),
                WorldTileGeometry.sectionOfWorld(y), WorldTileGeometry.sectionOfWorld(z));
        return new Footprint(host, new double[] {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ}, speed);
    }

    /**
     * Une colonne de chunk vient de se charger chez le client : ses sections se recoupent.
     *
     * @param chunkX la colonne
     * @param chunkZ la colonne
     */
    void chunkLoaded(int chunkX, int chunkZ) {
        unloaded.forgetHeights();
        for (int y = level.getMinSection(); y < level.getMaxSection(); y++) {
            service.invalidate(new SectionKey(dimension, chunkX, y, chunkZ));
        }
    }

    /** {@return les retraits de toutes les tuiles envoyées : le monde prédit se ferme} */
    SimCommandStream releaseAll() {
        return service.tick(List.of());
    }

    private void recut(AABB box) {
        int minX = WorldTileGeometry.sectionOfWorld(box.minX);
        int minY = WorldTileGeometry.sectionOfWorld(box.minY);
        int minZ = WorldTileGeometry.sectionOfWorld(box.minZ);
        int maxX = WorldTileGeometry.sectionOfWorld(box.maxX);
        int maxY = WorldTileGeometry.sectionOfWorld(box.maxY);
        int maxZ = WorldTileGeometry.sectionOfWorld(box.maxZ);
        for (int sx = minX; sx <= maxX; sx++) {
            for (int sy = minY; sy <= maxY; sy++) {
                for (int sz = minZ; sz <= maxZ; sz++) {
                    service.invalidate(new SectionKey(dimension, sx, sy, sz));
                }
            }
        }
    }
}
