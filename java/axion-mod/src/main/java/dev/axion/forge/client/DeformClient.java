package dev.axion.forge.client;

import dev.axion.asset.A3dSections;
import dev.axion.asset.GeometryTransfer;
import dev.axion.forge.AssemblyRuntime;
import dev.axion.diag.JavaMetrics;
import dev.axion.forge.AxionEntity;
import dev.axion.physics.DeformCommands;
import dev.axion.render.DeformAsset;
import dev.axion.render.DeformCpu;
import dev.axion.render.DeformFallback;
import dev.axion.render.DeformGeometry;
import dev.axion.render.DeformLod;
import dev.axion.render.DeformMorphs;
import dev.axion.render.DeformPage.Layer;
import dev.axion.render.DeformRegionTable;
import dev.axion.render.DeformStats;
import dev.axion.render.DeformStore;
import dev.axion.render.DeformSurface;
import dev.axion.render.MorphAsset;
import dev.axion.render.RenderAsset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/**
 * Le champ de déformation côté rendu (C-68, ADR-239) : ce que le client tient des pages {@code DEFORM_OUT}, le niveau de
 * déformation de chaque assembly à la frame, et le bloc d'enregistrements que les deux backends lisent — le natif au
 * GPU, le vanilla sur le CPU. Un seul état par client, comme {@code AxionRenderPass} ; render thread seul (INV-12).
 *
 * <p>Ce que {@link #feed} attend : le tampon {@code DEFORM_OUT} qu'un appel à {@code NativeBridge.replayDeformation} (ou
 * {@code applyDeformation}, côté serveur intégré) vient de remplir, copié tel quel. Le chantier qui câble la session
 * l'appelle après chaque tick du client (14.6) ; sans appel, aucune assembly n'a de champ et tout se dessine non déformé
 * (T-808).
 */
final class DeformClient {

    /** Pool de départ de chaque couche, en pages : il double jusqu'au plafond (14.6). */
    private static final int INITIAL_PAGES = 64;

    /** Plafond de chaque couche — plastique, élastique, résidus —, en pages de 256 nœuds : 1 Mi, 1 Mi et 256 Ki texels. */
    static final int[] CEILING_PAGES = {4096, 4096, 1024};

    /** La déformation de chaque assembly à la frame, par entité. */
    private static final Map<AxionEntity, Prepared> PREPARED = new IdentityHashMap<>();

    /** Les régions de chaque asset, par asset. */
    private static final Map<RenderAsset, Held> ASSETS = new WeakHashMap<>();

    /** Les cibles de forme de chaque asset, par ce que chaque definition en charge (R-1261) ; {@code null} : elles n'y bougent rien. */
    private static final Map<RenderAsset, Map<DeformMorphs.Loaded, Optional<MorphAsset>>> MORPHS = new WeakHashMap<>();

    /** Le nombre de régions de chaque assembly vue, par index de handle : refuse les pages d'une région qui n'existe pas. */
    private static final Map<Integer, Integer> REGION_COUNTS = new HashMap<>();

    private static final Uploader GPU = new Uploader();
    private static final DeformLod LOD = new DeformLod();
    private static DeformStore store;

    /** Le niveau que le gouverneur de qualité tient, de 0 à 4 : la distance le réduit, assembly par assembly (R-1250). */
    private static int globalLevel = 4;

    /** Le niveau de chaque assembly à sa dernière image préparée, par index de handle : ses variantes de mesh le lisent (R-1232). */
    private static final Map<Integer, Integer> LEVELS = new HashMap<>();

    /** {@code render.max_deform_pages_per_frame}. */
    private static int pagesPerFrame = 256;

    /** {@code render.vanilla_max_deformed_vertices}. */
    private static long vanillaMaxVertices = 100_000L;

    private static final DeformSurface.Counters CPU_COUNTERS = new DeformSurface.Counters();

    private static final JavaMetrics METRICS = JavaMetrics.GLOBAL;
    private static final JavaMetrics.Metric ASSEMBLIES = METRICS.gauge("axion.render.deformed_assemblies", "count");
    private static final JavaMetrics.Metric PAGES_PENDING = METRICS.gauge("axion.render.deform_pages_pending", "count");
    private static final JavaMetrics.Metric PAGES_UPLOADED = METRICS.counter("axion.render.deform_pages_uploaded", "count");
    private static final JavaMetrics.Metric PAGES_REFUSED = METRICS.counter("axion.render.deform_pages_refused", "count");
    private static final JavaMetrics.Metric POOL_FULL = METRICS.counter("axion.render.deform_pool_full", "count");
    private static final JavaMetrics.Metric POOL_BYTES = METRICS.gauge("axion.render.deform_gpu_bytes", "bytes");
    private static final JavaMetrics.Metric MORPHED = METRICS.gauge("axion.render.morphed_assemblies", "count");
    private static final JavaMetrics.Metric MORPH_BYTES = METRICS.gauge("axion.render.morph_gpu_bytes", "bytes");
    private static final JavaMetrics.Metric CPU_VERTICES = METRICS.gauge("axion.render.vanilla_deformed_vertices", "count");
    private static final JavaMetrics.Metric CPU_CAPPED = METRICS.counter("axion.render.vanilla_deformed_capped", "count");
    private static final JavaMetrics.Metric CPU_INVERTED = METRICS.counter("axion.render.deform_cpu_inverted_cells", "count");
    private static long reportedUploaded;
    private static long reportedRefused;
    private static long reportedPoolFull;
    private static long reportedCpuInverted;
    private static long frameCpuAdmitted;
    private static long frameCpuRefused;
    private static int frameCpuCapped;

    private DeformClient() {}

    /** Ce que l'on retient d'un asset : ses régions, ou {@code null} s'il n'en a pas. */
    private record Held(DeformAsset asset) {}

    /**
     * La déformation d'une assembly à cette frame.
     *
     * @param asset les régions de son asset
     * @param block ses enregistrements
     * @param level son niveau effectif
     * @param index index de son handle
     * @param generation génération du handle
     * @param shape les cibles de forme qu'elle montre (R-1261), ou {@code null} : aucune n'a de poids
     * @param shaped les sommets bougés par ces cibles, mesh par mesh, calculés à la demande (backend vanilla)
     * @param cpu les sommets déformés au CPU de chaque dessin, calculés à la demande (backend vanilla)
     * @param admitted vrai si le plafond du CPU laisse la déformer (backend vanilla)
     * @param torn les sommets déchirés de chaque mesh, calculés à la demande (backend vanilla, R-1281) ; une entrée
     *     {@code null} : aucun sommet du mesh n'est déchiré
     */
    record Prepared(DeformAsset asset, DeformRegionTable.Block block, int level, int index, int generation,
            MorphAsset.Shape shape, Map<Integer, float[][]> shaped, Map<DeformAsset.Draw, float[][]> cpu, boolean[] admitted,
            Map<Integer, boolean[]> torn) {}

    /** L'{@code Uploader} du store : le GPU du backend natif s'il y en a un, rien sinon (le vanilla lit le miroir). */
    private static final class Uploader implements DeformStore.Uploader {
        private DeformStore.Uploader target;

        @Override
        public void grow(Layer layer, int pages) {
            if (target != null) {
                target.grow(layer, pages);
            }
        }

        @Override
        public void write(Layer layer, int slot, byte[] page) {
            if (target != null) {
                target.write(layer, slot, page);
            }
        }

        @Override
        public void clear(Layer layer, int slot, int pages) {
            if (target != null) {
                target.clear(layer, slot, pages);
            }
        }

        @Override
        public void shrink(Layer layer, int pages) {
            if (target != null) {
                target.shrink(layer, pages);
            }
        }
    }

    /** {@return le champ tenu, créé à la première demande} */
    static DeformStore store() {
        if (store == null) {
            store = new DeformStore(GPU, INITIAL_PAGES, CEILING_PAGES);
        }
        return store;
    }

    /**
     * Règle le client sur la configuration.
     *
     * @param pages {@code render.max_deform_pages_per_frame}
     * @param vanillaVertices {@code render.vanilla_max_deformed_vertices}
     */
    static void configure(long pages, long vanillaVertices) {
        pagesPerFrame = (int) Math.max(1, Math.min(Integer.MAX_VALUE, pages));
        vanillaMaxVertices = Math.max(0, vanillaVertices);
    }

    /**
     * Donne au store le GPU du backend natif, ou le lui retire ({@code null}) : le miroir reste, il repart à la frame
     * suivante vers le nouveau (R-752).
     *
     * @param gpu les tampons du backend, ou {@code null}
     */
    static void attach(NativeDeform gpu) {
        GPU.target = gpu;
        if (gpu != null) {
            store().attach(GPU);
        }
    }

    /**
     * Prend les pages d'un tampon {@code DEFORM_OUT} (R-1230).
     *
     * @param bytes le tampon
     * @param offset sa première page
     * @param length ses octets
     * @return vrai s'il s'est lu jusqu'au bout
     */
    static boolean feed(byte[] bytes, int offset, int length) {
        return store().feed(bytes, offset, length,
                index -> REGION_COUNTS.getOrDefault(index, dev.axion.render.DeformPage.MAX_REGIONS));
    }

    /** {@return le niveau global de déformation, de 0 à 4} */
    static int globalLevel() {
        return globalLevel;
    }

    /** {@return le niveau de déformation que l'assembly tient à cette frame, ou -1 : aucun champ montré} */
    static int levelOf(AxionEntity entity) {
        Prepared prepared = PREPARED.get(entity);
        return prepared == null ? -1 : prepared.level();
    }

    /**
     * {@return le niveau de déformation de l'assembly à sa dernière image, de 0 à 4} Celui du gouverneur tant qu'elle n'en a pas
     * eu : une assembly qui apparaît ne montre pas un instant la variante d'un niveau qu'elle n'a pas.
     */
    static int lastLevel(AxionEntity entity) {
        return LEVELS.getOrDefault(AssemblyRuntime.handleIndexOf(entity), globalLevel);
    }

    /** {@return la déformation d'une assembly à cette frame, ou {@code null} : aucun champ, tout se dessine non déformé} */
    static Prepared preparedFor(AxionEntity entity) {
        return PREPARED.get(entity);
    }

    /**
     * {@return les régions d'un asset, ou {@code null} : il n'en déclare aucune}
     *
     * @param asset l'asset dessiné
     * @param container le conteneur compilé de l'asset, lu seulement à la première demande
     */
    static DeformAsset assetOf(RenderAsset asset, Supplier<byte[]> container) {
        Held held = ASSETS.get(asset);
        if (held == null) {
            byte[] a3d = container.get();
            DeformGeometry geometry = a3d == null ? null : DeformGeometry.parse(
                    A3dSections.section(a3d, "DEFM"), A3dSections.section(a3d, "STRC"), A3dSections.section(a3d, "NODE"));
            GeometryTransfer mesh = asset.mesh();
            held = new Held(geometry == null || geometry.regionCount() == 0 ? null : new DeformAsset(geometry, mesh));
            ASSETS.put(asset, held);
        }
        return held.asset();
    }

    /**
     * {@return les cibles de forme d'une definition sur l'asset qu'elle dessine, ou {@code null} : elle n'en charge pas}
     *
     * @param asset l'asset dessiné
     * @param loaded ce que la definition charge des cibles de son modèle, ou {@code null}
     */
    static MorphAsset morphsOf(RenderAsset asset, DeformMorphs.Loaded loaded) {
        if (loaded == null) {
            return null;
        }
        return MORPHS.computeIfAbsent(asset, any -> new WeakHashMap<>())
                .computeIfAbsent(loaded, any -> Optional.ofNullable(MorphAsset.of(loaded, asset.mesh())))
                .orElse(null);
    }

    /**
     * Prépare la déformation de la frame : le niveau de chaque assembly par la distance (R-1250, R-1251), son bloc
     * d'enregistrements, et ce que le CPU peut déformer (R-1243). Les pages sales partent au GPU, jusqu'au plafond de la
     * frame (T-912, T-913).
     *
     * @param assemblies les assemblies de la frame, chacune avec les régions de son asset ou {@code null}
     * @param assets les régions de chaque assembly, dans le même ordre
     * @param morphs les cibles de forme de chaque assembly, dans le même ordre, ou {@code null}
     * @param distances la distance de chaque assembly à la caméra
     * @param pixels la taille apparente de chacune, en pixels
     * @param present les rangs de handle des assemblies du monde, dans l'image ou non : leur champ est gardé. Le natif n'envoie
     *     que ce qui change : oublier une assembly dès qu'elle sort du cadre effaçait sa bosse pour toujours (A415)
     * @param cpu vrai pour le backend vanilla : ce que le plafond admet se calcule
     * @param governed le niveau que le gouverneur tient à cette image, de 0 à 4
     * @param floors le niveau sous lequel la definition de chaque assembly ne descend pas ({@code deformation.min_quality}), de 0
     *     à 4 ; 0 quand un niveau est imposé, ce choix l'emporte (R-840)
     */
    static void prepare(List<AxionEntity> assemblies, List<DeformAsset> assets, List<MorphAsset> morphs, float[] distances,
            float[] pixels, Set<Integer> present, boolean cpu, int governed, int[] floors) {
        globalLevel = governed;
        // Les niveaux d'abord : le champ garde au GPU les couches que lit la plus exigeante des assemblies de l'image.
        int[] levels = new int[assemblies.size()];
        int highest = governed;
        for (int rank = 0; rank < levels.length; rank++) {
            if (assets.get(rank) != null) {
                levels[rank] = DeformLod.floored(LOD.level(assemblies.get(rank).getId(), governed, pixels[rank]), governed, floors[rank]);
                highest = Math.max(highest, levels[rank]);
            }
        }
        store().hold(highest);
        PREPARED.clear();
        frameCpuAdmitted = 0;
        frameCpuRefused = 0;
        frameCpuCapped = 0;
        DeformStore field = store();
        List<Prepared> deformed = new ArrayList<>();
        List<Float> deformedDistances = new ArrayList<>();
        for (int rank = 0; rank < assemblies.size(); rank++) {
            AxionEntity entity = assemblies.get(rank);
            int index = AssemblyRuntime.handleIndexOf(entity);
            DeformAsset asset = assets.get(rank);
            if (asset == null) {
                continue;
            }
            REGION_COUNTS.put(index, asset.geometry().regionCount());
            int level = levels[rank];
            LEVELS.put(index, level);
            // ADR-246 : le natif écrit les couches de ce niveau seulement, et cède d'abord les champs que l'on voit le moins.
            DeformCommands.shared().request(index, level, distances[rank]);
            if (level <= 0 || !field.hasField(index, AssemblyRuntime.GENERATION)) {
                continue;
            }
            DeformRegionTable.Block block =
                    DeformRegionTable.block(asset.geometry(), field, index, AssemblyRuntime.GENERATION, level);
            if (block.active() == 0) {
                continue;
            }
            // R-1261 : le poids de chaque cible vient du champ que cette image montre.
            MorphAsset own = morphs.get(rank);
            MorphAsset.Shape shape = own == null ? null : own.shape(
                    DeformStats.readings(asset.geometry(), field, index, AssemblyRuntime.GENERATION, own.sources()));
            Prepared prepared = new Prepared(asset, block, level, index, AssemblyRuntime.GENERATION, shape, new HashMap<>(),
                    new HashMap<>(), new boolean[] {true}, new HashMap<>());
            PREPARED.put(entity, prepared);
            deformed.add(prepared);
            deformedDistances.add(distances[rank]);
        }
        LOD.endFrame();
        REGION_COUNTS.keySet().retainAll(present);
        LEVELS.keySet().retainAll(present);
        DeformCommands.shared().retainOnly(present);
        field.retainOnly(present);
        field.drain(pagesPerFrame);
        if (cpu) {
            admitCpu(deformed, deformedDistances);
        }
    }

    /** R-1243 : les plus proches se déforment tant que le plafond de sommets de la frame le permet. */
    private static void admitCpu(List<Prepared> deformed, List<Float> distances) {
        int[] vertices = new int[deformed.size()];
        float[] far = new float[deformed.size()];
        for (int rank = 0; rank < vertices.length; rank++) {
            Prepared one = deformed.get(rank);
            vertices[rank] = one.asset().deformableVertices()
                    + (one.shape() == null ? 0 : one.shape().vertices(one.asset()::deformable));
            far[rank] = distances.get(rank);
        }
        DeformFallback.Share share = DeformFallback.share(vertices, far, vanillaMaxVertices);
        for (int rank = 0; rank < vertices.length; rank++) {
            deformed.get(rank).admitted()[0] = share.admitted()[rank];
        }
        frameCpuAdmitted += share.vertices();
        frameCpuRefused += share.refusedVertices();
        frameCpuCapped += share.refused();
    }

    /**
     * Les sommets déformés d'un dessin, sur le CPU (R-1243) : le calcul d'une assembly se fait une fois par frame.
     *
     * @param prepared la déformation de l'assembly
     * @param asset son asset dessiné
     * @param meshRank rang du mesh
     * @param node node qui le porte
     * @param nodeFlags drapeaux du node
     * @param skinned vrai si ses positions sont celles que la palette a portées, dans l'espace de l'asset
     * @param positions positions du mesh, à partir de {@code first}
     * @param normals ses normales
     * @param first sommet de la première place des tableaux
     * @return positions et normales déformées du mesh seul, ou {@code null} : il ne se déforme pas, ou le plafond du CPU
     *     l'a refusé
     */
    static float[][] cpuMesh(Prepared prepared, RenderAsset asset, int meshRank, int node, int nodeFlags, boolean skinned,
            float[] positions, float[] normals, int first) {
        if (prepared == null || !prepared.admitted()[0]) {
            return null;
        }
        DeformAsset.Draw draw = prepared.asset().draw(meshRank, node, nodeFlags, skinned);
        if (draw == null || !prepared.block().anyActive(draw.regions())) {
            return null;
        }
        // Le dessin, pas le mesh : deux nodes qui portent le même mesh n'ont pas la même matrice de part.
        if (prepared.cpu().containsKey(draw)) {
            return prepared.cpu().get(draw);
        }
        DeformSurface.Lattice[] lattices = lattices(prepared);
        float[][] moved = DeformCpu.mesh(asset.mesh(), meshRank, positions, normals, first, draw, lattices, CPU_COUNTERS);
        prepared.cpu().put(draw, moved);
        return moved;
    }

    /**
     * {@return les cibles de forme que l'assembly montre à cette frame, ou {@code null}} Aucune si le plafond du CPU l'a refusée :
     * elle se dessine alors au repos, tout entière.
     */
    static MorphAsset.Shape shapeOf(AxionEntity entity) {
        Prepared prepared = PREPARED.get(entity);
        return prepared == null || !prepared.admitted()[0] ? null : prepared.shape();
    }

    /**
     * {@return les positions et les normales d'un mesh au repos que ses cibles de forme bougent, à partir de son premier sommet, ou
     * {@code null} : rien ne le bouge} Pour un mesh sans squelette ; un mesh skinné les reçoit avant ses os
     * ({@link dev.axion.render.CpuSkinning#shape}). Le calcul se fait une fois par frame.
     */
    static float[][] cpuShape(Prepared prepared, int meshRank) {
        if (prepared == null || prepared.shape() == null || !prepared.admitted()[0]) {
            return null;
        }
        return prepared.shape().touches(meshRank)
                ? prepared.shaped().computeIfAbsent(meshRank, prepared.shape()::mesh)
                : null;
    }

    /**
     * {@return le mesh que cette frame dessine pour un dessin de l'assembly} Sa version découpée s'il montre un champ (ADR-234
     * D11), {@code meshRank} sinon : ce que comptent les triangles publiés.
     */
    static int drawnMesh(AxionEntity entity, int meshRank) {
        Prepared prepared = PREPARED.get(entity);
        return prepared != null && prepared.admitted()[0]
                && prepared.block().anyActive(prepared.asset().regionsOf(meshRank))
                ? prepared.asset().drawn(meshRank)
                : meshRank;
    }

    /**
     * Les sommets déchirés d'un mesh (R-1281, ADR-246) : ceux dont le résidu porte le drapeau, au niveau montré. Le calcul
     * d'une assembly se fait une fois par frame, et ne coûte rien sans résidus montrés.
     *
     * @param prepared la déformation de l'assembly, ou {@code null}
     * @param asset son asset dessiné
     * @param meshRank rang du mesh
     * @return un drapeau par sommet du mesh, à partir de son premier ; {@code null} si aucun n'est déchiré
     */
    static boolean[] cpuTorn(Prepared prepared, RenderAsset asset, int meshRank) {
        if (prepared == null) {
            return null;
        }
        if (prepared.torn().containsKey(meshRank)) {
            return prepared.torn().get(meshRank);
        }
        boolean[] torn = DeformCpu.torn(asset.mesh(), meshRank, lattices(prepared));
        prepared.torn().put(meshRank, torn);
        return torn;
    }

    private static DeformSurface.Lattice[] lattices(Prepared prepared) {
        return DeformCpu.lattices(prepared.asset().geometry(), store(), prepared.index(), prepared.generation(),
                prepared.level());
    }

    /**
     * Les statistiques du champ que les pistes d'une assembly lisent (14.8, R-1260).
     *
     * @param entity l'assembly
     * @param asset les régions de son asset, ou {@code null}
     * @param sources les sources que ses pistes lisent
     * @param received les lectures que le serveur envoie
     * @return les lectures reçues, plus celles du champ ; les mêmes si aucune statistique n'est lue
     */
    static Map<String, Float> withReadings(AxionEntity entity, DeformAsset asset, List<String> sources,
            Map<String, Float> received) {
        if (asset == null || sources.isEmpty() || store == null) {
            return received;
        }
        int index = AssemblyRuntime.handleIndexOf(entity);
        Map<String, Float> own = DeformStats.readings(asset.geometry(), store, index, AssemblyRuntime.GENERATION, sources);
        if (own.isEmpty()) {
            return received;
        }
        Map<String, Float> merged = new HashMap<>(received);
        merged.putAll(own);
        return merged;
    }

    /** Publie les jauges et compteurs de la frame (B-25, R-1295) : ce que le champ a coûté, et ce qu'il n'a pas pu. */
    static void report(NativeGlBackend gpu) {
        ASSEMBLIES.set(PREPARED.size());
        if (store == null) {
            return;
        }
        PAGES_PENDING.set(store.pending());
        DeformStore.Counters counters = store.counters();
        PAGES_UPLOADED.add(counters.pagesUploaded() - reportedUploaded);
        PAGES_REFUSED.add(counters.pagesRefused() - reportedRefused);
        POOL_FULL.add(counters.poolFull() - reportedPoolFull);
        reportedUploaded = counters.pagesUploaded();
        reportedRefused = counters.pagesRefused();
        reportedPoolFull = counters.poolFull();
        POOL_BYTES.set(gpu == null ? 0 : gpu.deformBytes());
        MORPHED.set(PREPARED.values().stream().filter(prepared -> prepared.shape() != null).count());
        MORPH_BYTES.set(gpu == null ? 0 : gpu.morphBytes());
        CPU_VERTICES.set(frameCpuAdmitted);
        CPU_CAPPED.add(frameCpuCapped);
        CPU_INVERTED.add(CPU_COUNTERS.invertedCells - reportedCpuInverted);
        reportedCpuInverted = CPU_COUNTERS.invertedCells;
    }

    /** {@return les assemblies déformées que la dernière image a montrées} */
    static int shown() {
        return PREPARED.size();
    }

    /** {@return les sommets que la dernière image a déformés au CPU, puis ceux que le plafond a laissés non déformés} */
    static long[] cpuVertices() {
        return new long[] {frameCpuAdmitted, frameCpuRefused};
    }

    /** {@return les octets de GPU que la déformation à Q-1 rendrait} */
    static long reclaimable() {
        return store == null || GPU.target == null ? 0 : store.reclaimable(1);
    }

    /** {@return le niveau d'une taille apparente, pour les essais} */
    static DeformLod lod() {
        return LOD;
    }

    /** Les ressources sont rechargées (R-752) : les régions de chaque asset se relisent, le champ tenu reste. */
    static void assetsReloaded() {
        ASSETS.clear();
        MORPHS.clear();
    }

    /** Remet tout à zéro : le monde est quitté, ou les ressources rechargées (R-752). */
    static void reset() {
        PREPARED.clear();
        ASSETS.clear();
        MORPHS.clear();
        REGION_COUNTS.clear();
        DeformCommands.shared().clear();
        store = null;
        GPU.target = null;
    }
}
