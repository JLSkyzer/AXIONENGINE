package dev.axion.forge;

import dev.axion.lifecycle.AxionRuntime;
import dev.axion.physics.SimCommandProvider;
import dev.axion.physics.SimCommandStream;
import dev.axion.world.DimensionId;
import dev.axion.world.TerrainColumnTable;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Le relief des chunks chargés, pour l'échelle des distances (ADR-207 D5, précision du 2026-12-17, A178) : le pont Forge
 * de {@link TerrainColumnTable}, une table pour le serveur et une pour le client (un client intégré reçoit aussi ses
 * propres événements de chunk, sur son thread de rendu ; les dimensions portent les mêmes clés des deux côtés).
 *
 * <p>Abonné dès la construction du mod : un serveur charge ses chunks d'apparition avant de démarrer, et la table doit
 * les connaître quand une échelle entre en vigueur. Une colonne se lit du heightmap {@code MOTION_BLOCKING}, que le
 * serveur et le client tiennent tous deux, en descendant sous les fluides jusqu'au premier bloc qui arrête le mouvement.
 */
public final class TerrainColumns {

    /** Les chunks chargés du serveur. */
    public static final TerrainColumnTable SERVER = new TerrainColumnTable();
    /** Les chunks chargés du client. */
    public static final TerrainColumnTable CLIENT = new TerrainColumnTable();

    private TerrainColumns() {}

    /** Les abonnements aux événements de Forge ; une instance sur le bus suffit. */
    public static final class Events {

        private static TerrainColumnTable table(LevelAccessor level) {
            return level.isClientSide() ? CLIENT : SERVER;
        }

        private static long dimension(LevelAccessor level) {
            return level instanceof Level real ? DimensionId.of(real.dimension().location().toString()) : 0L;
        }

        /** Un chunk chargé entre au relief suivi. */
        @SubscribeEvent
        public void onChunkLoad(ChunkEvent.Load event) {
            if (event.getLevel() instanceof Level level && event.getChunk() instanceof LevelChunk) {
                table(level).loaded(dimension(level), event.getChunk().getPos().x, event.getChunk().getPos().z);
            }
        }

        /** Un chunk déchargé en sort. */
        @SubscribeEvent
        public void onChunkUnload(ChunkEvent.Unload event) {
            if (event.getLevel() instanceof Level level) {
                table(level).unloaded(dimension(level), event.getChunk().getPos().x, event.getChunk().getPos().z);
            }
        }

        /** Un niveau déchargé : sa dimension s'oublie. */
        @SubscribeEvent
        public void onLevelUnload(LevelEvent.Unload event) {
            if (event.getLevel() instanceof Level level) {
                table(level).forget(dimension(level));
            }
        }

        private static void changed(LevelAccessor level, BlockPos pos) {
            if (level instanceof ServerLevel server) {
                SERVER.changed(dimension(server), pos.getX() >> 4, pos.getZ() >> 4);
            }
        }

        /** Un bloc cassé au serveur. */
        @SubscribeEvent
        public void onBlockBreak(BlockEvent.BreakEvent event) {
            changed(event.getLevel(), event.getPos());
        }

        /** Un bloc posé au serveur. */
        @SubscribeEvent
        public void onBlockPlace(BlockEvent.EntityPlaceEvent event) {
            changed(event.getLevel(), event.getPos());
        }

        /** Presque tout changement de bloc du serveur avertit ses voisins (fiche 5.30). */
        @SubscribeEvent
        public void onNeighborNotify(BlockEvent.NeighborNotifyEvent event) {
            changed(event.getLevel(), event.getPos());
        }
    }

    /**
     * {@return la colonne d'un chunk chargé de ce niveau, {@code {bas, dessus}}, dessus exclu ; {@code null} s'il n'est
     * pas chargé} Le dessus est un de plus que le plus haut bloc qui arrête le mouvement, fluides exclus ; un chunk vide
     * rend un dessus égal au bas.
     *
     * @param level le niveau
     * @param chunkX l'abscisse du chunk
     * @param chunkZ l'ordonnée du chunk
     */
    public static int[] column(Level level, int chunkX, int chunkZ) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
        if (chunk == null) {
            return null;
        }
        int bottom = level.getMinBuildHeight();
        int top = bottom;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                while (y >= bottom && !chunk.getBlockState(pos.set((chunkX << 4) + x, y, (chunkZ << 4) + z))
                        .blocksMotion()) {
                    y--;
                }
                if (y + 1 > top) {
                    top = y + 1;
                }
            }
        }
        return new int[] {bottom, top};
    }

    /**
     * {@return les dimensions du serveur dont le relief compte : une échelle des distances y est en vigueur, ou une de ses
     * assemblies porte la sienne (A181)}
     *
     * @param runtime le runtime
     */
    static Set<Long> scaledDimensions(AxionRuntime runtime) {
        Set<Long> scaled = new HashSet<>();
        runtime.distanceScales().scaledDimensions().forEach(name -> scaled.add(DimensionId.of(name)));
        return scaled;
    }

    /**
     * {@return le fournisseur de commandes du serveur : le relief de ses dimensions à l'échelle}
     *
     * @param server le serveur
     * @param runtime le runtime, qui tient l'échelle de chaque dimension
     */
    static SimCommandProvider serverProvider(MinecraftServer server, AxionRuntime runtime) {
        // Une session native neuve démarre avec le serveur : tout le relief repart.
        SERVER.markChanged();
        return new SimCommandProvider() {
            @Override
            public SimCommandStream commandsForTick(long tick) {
                SimCommandStream stream = new SimCommandStream();
                SERVER.encode(stream, scaledDimensions(runtime), (dimension, x, z) -> {
                    for (ServerLevel level : server.getAllLevels()) {
                        if (DimensionId.of(level.dimension().location().toString()) == dimension) {
                            return column(level, x, z);
                        }
                    }
                    return null;
                });
                return stream;
            }

            @Override
            public boolean quiet() {
                return !SERVER.pending(scaledDimensions(runtime));
            }
        };
    }
}
