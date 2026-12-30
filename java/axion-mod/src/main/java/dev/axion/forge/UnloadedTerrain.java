package dev.axion.forge;

import dev.axion.config.AxionConfig;
import dev.axion.config.ConfigSchema;
import dev.axion.world.NeighbourGround;
import dev.axion.world.UnloadedSections;
import dev.axion.world.UnloadedSections.Reason;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ce qu'une section non chargée a de vide (CAP-112, ADR-212 D6, R-647) : la part Forge de {@link UnloadedSections}.
 *
 * <p>Le cas 1 lit la hauteur de construction du niveau ; le cas 2, la déclaration de la dimension
 * ({@code dev.axion.world.TerrainTable}) ; le cas 3, au serveur, le sol que le générateur de la dimension estime
 * sans générer ({@link ChunkGenerator#getBaseHeight}, que Minecraft emploie pour placer ses structures), au plus haut
 * de neuf points de la colonne, plus une marge. Un générateur qui lève ou rend un sol hors de la hauteur de construction
 * perd le cas 3 pour sa dimension, dit une fois au journal. Le client, qui n'a pas de générateur, estime le sol d'après les
 * chunks voisins qu'il a reçus ({@link NeighbourGround}, amendement A414).
 *
 * <p>Seul {@code dev.axion.forge} touche Minecraft (R-401). Thread du serveur, ou du client pour son monde prédit.
 */
public final class UnloadedTerrain {

    private static final Logger LOGGER = LoggerFactory.getLogger("axion");

    /** Aucune section non chargée n'est vide : R-640 seule. */
    public static final UnloadedTerrain SOLID = new UnloadedTerrain(dimension -> false, false, 0);

    /** Les sols estimés gardés au plus : ceux d'une course de 64 colonnes, quatre fois pour chacun de 32 véhicules. */
    private static final int GROUND_CACHE = 8192;

    /** Les points de la colonne où le sol s'estime, sur chaque axe : ses bords et son milieu. */
    private static final int[] SAMPLES = {0, 8, 15};

    /** Les blocs d'un chunk sur chaque axe horizontal. */
    private static final int CHUNK_SIZE = 16;

    private final Predicate<String> declaredNone;
    /** La portée, en colonnes, où un client cherche une voisine chargée ; 0 au serveur, qui a le générateur. */
    private final int neighbourReach;
    /** Au client, le plus haut bloc de chaque colonne reçue, gardé jusqu'à {@link #forgetHeights}. */
    private final Map<Long, Integer> tops = new HashMap<>();
    /** Vrai pour estimer le sol (cas 3) ; un essai peut le couper pour voler sous la hauteur de construction. */
    private volatile boolean estimateGround;
    private final int margin;
    /** Le sol estimé de chaque colonne, par dimension et colonne : le générateur est déterministe. */
    private final Map<GroundKey, Integer> grounds = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<GroundKey, Integer> eldest) {
            return size() > GROUND_CACHE;
        }
    };
    /** Les dimensions dont le générateur a échoué : sans cas 3. */
    private final Set<String> refused = new HashSet<>();
    private long estimates;
    private long estimateNanos;

    private record GroundKey(String dimension, int x, int z) {}

    /**
     * @param declaredNone vrai pour une dimension {@code <ns>:<chemin>} déclarée sans terrain (cas 2)
     * @param estimateGround vrai pour estimer le sol par le générateur (cas 3, au serveur)
     * @param margin la marge au-dessus du sol estimé, en blocs
     */
    public UnloadedTerrain(Predicate<String> declaredNone, boolean estimateGround, int margin) {
        this(declaredNone, estimateGround, margin, 0);
    }

    /**
     * Le terrain non chargé du monde prédit d'un client (amendement A414) : le sol s'estime par les colonnes voisines reçues.
     * {@code world.terrain.*} est de la configuration du serveur, qu'un client distant n'a pas : ses défauts s'appliquent ici.
     *
     * @param declaredNone vrai pour une dimension déclarée sans terrain (cas 2)
     * @param reach la portée où chercher une voisine, en colonnes ; plus que le rayon des tuiles, le chunk du véhicule est
     *     toujours à portée
     * @return ce qu'une section sans son chunk a de vide pour ce client
     */
    public static UnloadedTerrain ofClient(Predicate<String> declaredNone, int reach) {
        AxionConfig defaults = AxionConfig.defaults(ConfigSchema.Scope.SERVER);
        return new UnloadedTerrain(declaredNone, defaults.getBoolean("world.terrain.ground_estimate"),
                (int) defaults.getInt("world.terrain.ground_margin"), reach);
    }

    private UnloadedTerrain(Predicate<String> declaredNone, boolean estimateGround, int margin, int neighbourReach) {
        this.neighbourReach = neighbourReach;
        this.declaredNone = declaredNone;
        this.estimateGround = estimateGround;
        this.margin = margin;
    }

    /**
     * {@return pourquoi une section non chargée est vide, ou {@link Reason#SOLID}}
     *
     * @param level son niveau, jamais {@code null}
     * @param sectionX index de section sur x
     * @param sectionY index de section sur y
     * @param sectionZ index de section sur z
     */
    public Reason section(Level level, int sectionX, int sectionY, int sectionZ) {
        if (sectionY < level.getMinSection() || sectionY >= level.getMaxSection()) {
            return Reason.OUTSIDE_BUILD_HEIGHT;
        }
        return UnloadedSections.section(column(level, sectionX, sectionZ), sectionY);
    }

    /**
     * {@return vrai si toute section de la colonne entre deux hauteurs serait vide sans son chunk}
     *
     * @param level son niveau
     * @param chunkX la colonne
     * @param chunkZ la colonne
     * @param minY la plus basse hauteur, en blocs
     * @param maxY la plus haute
     */
    public boolean voidSpan(Level level, int chunkX, int chunkZ, double minY, double maxY) {
        if (level == null) {
            return false;
        }
        // Le cas 1 et le cas 2 suffisent souvent : le générateur n'est interrogé que s'ils ne disent pas vide.
        UnloadedSections.Column known = new UnloadedSections.Column(level.getMinSection(), level.getMaxSection(),
                declaredNone.test(dimensionOf(level)), UnloadedSections.NO_GROUND, margin);
        if (UnloadedSections.voidSpan(known, minY, maxY)) {
            return true;
        }
        return UnloadedSections.voidSpan(column(level, chunkX, chunkZ), minY, maxY);
    }

    /**
     * Coupe ou rétablit le cas 3, pour un essai qui vole sous la hauteur de construction sans dépendre du générateur.
     *
     * @param estimate vrai pour estimer le sol
     * @return la valeur d'avant
     */
    boolean estimateGround(boolean estimate) {
        boolean before = estimateGround;
        estimateGround = estimate;
        return before;
    }

    /** {@return le nombre de sols estimés par le générateur, et leur durée totale en nanosecondes} */
    public long[] estimates() {
        return new long[] {estimates, estimateNanos};
    }

    private UnloadedSections.Column column(Level level, int chunkX, int chunkZ) {
        String dimension = dimensionOf(level);
        boolean none = declaredNone.test(dimension);
        int ground = none ? UnloadedSections.NO_GROUND : ground(level, dimension, chunkX, chunkZ);
        return new UnloadedSections.Column(level.getMinSection(), level.getMaxSection(), none, ground, margin);
    }

    private static String dimensionOf(Level level) {
        return level.dimension().location().toString();
    }

    /** Oublie les hauteurs lues chez les voisines : un chunk vient d'arriver, ou leurs blocs ont pu changer. */
    public void forgetHeights() {
        tops.clear();
    }

    /** Le plus haut bloc d'une colonne reçue par le client ; {@link UnloadedSections#NO_GROUND} sans son chunk. */
    private int top(Level level, int chunkX, int chunkZ) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
        if (chunk == null) {
            return UnloadedSections.NO_GROUND;
        }
        return tops.computeIfAbsent(ChunkPos.asLong(chunkX, chunkZ), key -> {
            int highest = level.getMinBuildHeight() - 1;
            for (int x = 0; x < CHUNK_SIZE; x++) {
                for (int z = 0; z < CHUNK_SIZE; z++) {
                    highest = Math.max(highest, chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z));
                }
            }
            return highest;
        });
    }

    /** Le sol estimé d'une colonne, au plus haut de ses neuf points ; {@link UnloadedSections#NO_GROUND} sans cas 3. */
    private int ground(Level level, String dimension, int chunkX, int chunkZ) {
        if (estimateGround && neighbourReach > 0) {
            return NeighbourGround.estimate((x, z) -> top(level, x, z), chunkX, chunkZ, neighbourReach);
        }
        if (!estimateGround || !(level instanceof ServerLevel server) || refused.contains(dimension)) {
            return UnloadedSections.NO_GROUND;
        }
        GroundKey key = new GroundKey(dimension, chunkX, chunkZ);
        Integer cached = grounds.get(key);
        if (cached != null) {
            return cached;
        }
        long start = System.nanoTime();
        int highest = Integer.MIN_VALUE;
        try {
            ChunkGenerator generator = server.getChunkSource().getGenerator();
            for (int dx : SAMPLES) {
                for (int dz : SAMPLES) {
                    int top = generator.getBaseHeight(chunkX * 16 + dx, chunkZ * 16 + dz,
                            Heightmap.Types.WORLD_SURFACE_WG, server, server.getChunkSource().randomState());
                    if (top < server.getMinBuildHeight() || top > server.getMaxBuildHeight()) {
                        refuse(dimension, generator, "sol estimé " + top + " hors de la hauteur de construction ["
                                + server.getMinBuildHeight() + " ; " + server.getMaxBuildHeight() + "]");
                        return UnloadedSections.NO_GROUND;
                    }
                    highest = Math.max(highest, top);
                }
            }
        } catch (RuntimeException failure) {
            refuse(dimension, null, "le générateur a levé " + failure);
            return UnloadedSections.NO_GROUND;
        } finally {
            estimates++;
            estimateNanos += System.nanoTime() - start;
        }
        // getBaseHeight rend la hauteur du premier bloc libre : le sol est le bloc d'en dessous.
        int ground = highest - 1;
        grounds.put(key, ground);
        return ground;
    }

    private void refuse(String dimension, ChunkGenerator generator, String why) {
        if (refused.add(dimension)) {
            LOGGER.warn("ADR-212 D6 : la dimension {} n'a pas de sol estimé{} ({}) ; ses sections non chargées sous sa "
                    + "hauteur de construction restent pleines", dimension,
                    generator == null ? "" : " par " + generator.getClass().getName(), why);
        }
    }
}
