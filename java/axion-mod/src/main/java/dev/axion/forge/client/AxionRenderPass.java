package dev.axion.forge.client;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.axion.AxionMod;
import dev.axion.api.content.ChannelOutput;
import dev.axion.asset.A3dSections;
import dev.axion.asset.AssetRegistry;
import dev.axion.asset.NativeAssetLoader;
import dev.axion.bootstrap.BootstrapOutcome;
import dev.axion.bridge.NativeBridge;
import dev.axion.config.AxionConfig;
import dev.axion.config.ConfigLoader;
import dev.axion.config.ConfigSchema.Scope;
import dev.axion.debug.DebugGeometry;
import dev.axion.debug.DebugOverlays;
import dev.axion.definition.Definition;
import dev.axion.definition.VehicleExtensions;
import dev.axion.diag.Texts;
import dev.axion.forge.AxionEntity;
import dev.axion.forge.RuntimeAccess;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.diag.JavaMetrics;
import dev.axion.net.AnimationLayers;
import dev.axion.net.Interpolation;
import dev.axion.net.ServerClock;
import dev.axion.physics.AssemblyBodies;
import dev.axion.quality.QualityChange;
import dev.axion.quality.QualityCommands;
import dev.axion.quality.QualityController;
import dev.axion.quality.QualityOptions;
import dev.axion.quality.QualityProfile;
import dev.axion.quality.QualitySubsystem;
import dev.axion.render.AddonSinks;
import dev.axion.render.AnimationCommands;
import dev.axion.render.AnimationSync;
import dev.axion.render.ArticulatedBounds;
import dev.axion.render.BackendSelection;
import dev.axion.render.BodyRig;
import dev.axion.render.BodySkeleton;
import dev.axion.render.CpuSkinning;
import dev.axion.render.GpuDegradation;
import dev.axion.render.GpuPassTimings;
import dev.axion.render.LayerWeights;
import dev.axion.render.MeshCache;
import dev.axion.render.MissingClientAssets;
import dev.axion.render.DefinitionRender;
import dev.axion.render.DetailNodes;
import dev.axion.render.NodeLooks;
import dev.axion.render.NativeCulling;
import dev.axion.render.ProceduralTracks;
import dev.axion.render.RenderAsset;
import dev.axion.render.RenderCapabilities;
import dev.axion.render.RenderPrepCodec;
import dev.axion.render.ShaderVariants;
import dev.axion.render.ShaderpackProbe;
import dev.axion.render.ShownModels;
import dev.axion.render.TrackLinks;
import dev.axion.seat.SeatPlacement;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;
import org.joml.Quaternionf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Passe de rendu centrale des assemblies (ADR-118, §19.1, §19.10).
 *
 * <p>AXION dessine ses objets <b>en plus</b> du monde vanilla, dans le même framebuffer, sans
 * altérer aucune passe vanilla (§19.1). Une seule passe collecte les assemblies visibles et
 * les confie au backend actif — pas un rendu par entité — pour que culling (C-64) et
 * instancing (C-65) puissent s'y loger. Chaque passe a son stage (R-1570) : OPAQUE, CUTOUT et
 * EMISSIVE à {@code AFTER_ENTITIES}, TRANSLUCENT à {@code AFTER_TRANSLUCENT_BLOCKS}, DEBUG à
 * {@code AFTER_PARTICLES}.
 *
 * <p>Le backend est choisi au chargement de chaque monde client et après chaque rechargement des
 * ressources (R-1490), d'après {@code render.backend} relu à ce moment-là ; celui qu'il remplace
 * rend d'abord ce qu'il tient sur le GPU. Tout se passe sur le render thread, sauf le
 * chargement des assets (ADR-119, ADR-122) : le {@link MeshCache} confie à un thread de fond le
 * maillage, l'apparence des meshes et la préparation des textures, puis téléverse celles-ci sur
 * le render thread ; le backend dessine une boîte de repli tant que rien n'a abouti. Chaque choix
 * de backend journalise, en une entrée, ce qu'il sait faire et ce qu'il ne sait pas faire
 * (R-1493).
 *
 * <p>Les overlays de debug (C-67, ADR-121) forment la passe DEBUG ; leur géométrie est
 * demandée au natif une fois par tick client, et seulement s'ils sont allumés (R-2280). Une
 * erreur les éteint sans arrêter le rendu des assemblies.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class AxionRenderPass {

    private static final Logger LOGGER = LoggerFactory.getLogger("axion");

    /**
     * Identifiants des mods de shaders sous Forge : leur présence fait interroger l'état de leur
     * shaderpack, qui seul impose vanilla (fiche 5.48, ADR-129).
     */
    private static final String[] SHADER_MODS = {"oculus", "iris"};

    /** Sonde de l'état du shaderpack ; créée au premier choix de backend. Render thread seul. */
    private static ShaderpackProbe shaderpack;

    /** Shaderpack en usage au dernier choix de backend : un changement le fait refaire (R-1490). */
    private static boolean shaderpackAtSelection;

    /** Vrai une fois dit qu'un mod de shaders est là sans que l'état de son pack se lise. */
    private static boolean shaderpackUnreadableLogged;

    /** Backend actif ; {@code null} tant qu'aucun monde n'a été chargé. Render thread seul. */
    private static RenderBackend backend;

    /** Choix de backend depuis le lancement. Render thread seul. */
    private static int backendStarts;

    /**
     * Vrai après qu'un shader compilé à la demande a été refusé (R-761) : le natif n'est plus retenté
     * avant le prochain rechargement des ressources ou le prochain monde. Render thread seul.
     */
    private static boolean nativeRefused;

    /** Vrai après une erreur de rendu : la passe se tait plutôt que d'échouer à chaque frame. */
    private static boolean failed;

    /**
     * Thread de fond des chargements de maillage (décision 2 d'ADR-119) : dédié, pour qu'un
     * décodage ne prenne jamais la place d'un travail de Minecraft, et démon, pour ne pas
     * retenir la fermeture du processus.
     */
    private static final Executor LOADER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "AXION mesh loader");
        thread.setDaemon(true);
        return thread;
    });

    /** Maillages chargés ; créé au premier besoin. Render thread seul. */
    private static MeshCache meshes;

    /**
     * Le culling natif des frames (C-64, ADR-154), créé avec le cache de maillages ; {@code null}
     * sans natif, ou après un échec : tout est alors dessiné, comme avant lui.
     */
    private static NativeCulling culling;

    /** Ce que le contexte de rendu a reçu de l'animation de chaque assembly (ADR-155), créé avec lui. */
    private static AnimationSync animations;

    /** Un refus des commandes d'animation par le natif, signalé une fois. */
    private static boolean animationRefusalLogged;

    /** {@code render.max_distance} et {@code render.lod_bias}, lus au choix du backend. */
    private static float maxDistance = 128f;
    private static int lodBias;

    /** Le gouverneur de qualité (C-77, ADR-192) : les niveaux, que la commande client force. Render thread. */
    private static final QualityController QUALITY = new QualityController();

    /** Ce que l'éclairage forcé demandait au dernier choix du backend (ADR-192 D1). */
    private static Optional<Boolean> lightingAtSelection = Optional.empty();

    /** Le contexte qui a reçu le dernier profil de qualité, et ce profil : il n'est remis qu'au changement. */
    private static NativeCulling qualityTarget;
    private static QualityProfile qualitySent;
    private static boolean qualityRefusalLogged;

    /** {@code render.vanilla_max_skinned_vertices}, lu au choix du backend (R-742). */
    private static long vanillaMaxSkinnedVertices = 50_000L;

    /**
     * Ce que le culling a décidé de chaque candidate à la dernière frame, pour les overlays {@code lod} et
     * {@code culling} : son niveau si elle est retenue, -1 si elle est écartée. Rempli seulement quand l'un
     * d'eux est allumé (R-2280).
     */
    private static final Map<AxionEntity, Integer> FRAME_DECISIONS = new java.util.IdentityHashMap<>();

    /** Triangles des dessins de la dernière frame (T-485, {@code budgets.max_triangles_frame}). */
    private static long lastTriangles;

    /** Les assemblies retenues à la passe opaque, que la passe translucide de la frame reprend. */
    private static List<RenderBackend.Assembly> frameAssemblies = List.of();

    /** Les modèles qu'une definition demande et que ce client n'a pas, avertis une fois (R-1640). */
    private static final MissingClientAssets MISSING = new MissingClientAssets();

    /** Les corps de chaque definition dessinée, par identifiant (ADR-151 D9), sur le fil de rendu. */
    private static final Map<String, Rig> RIGS = new HashMap<>();

    /**
     * Le modèle que dessine chaque assembly (CAP-33) : l'ancien, avec ses corps, tant qu'un neuf charge. Fil de rendu.
     */
    private static final ShownModels<AxionEntity, RenderAsset, Rig> SHOWN = new ShownModels<>();

    /** Overlays de debug allumés : la commande client les modifie, la passe les lit. */
    private static final DebugOverlays OVERLAYS = new DebugOverlays();

    /** Géométrie et dessin des overlays de debug. Thread client seul. */
    private static final DebugOverlayRenderer DEBUG = new DebugOverlayRenderer(OVERLAYS);

    /** Faux : les passes d'AXION ne dessinent rien. Seul le banc de rendu le coupe (ADR-126). */
    private static boolean passesEnabled = true;

    /** Relevé de la dernière passe opaque. Render thread seul. */
    private static FrameStats lastFrame = new FrameStats(0, 0);

    /** Ce que la tenue du budget GPU a fait à la dernière frame (R-750, ADR-133). Render thread. */
    private static MeshCache.Residency lastResidency = new MeshCache.Residency(0, 0, false);

    /**
     * Paliers de la tenue du budget GPU (R-750, T-484), créés avec le cache ; chaque transition
     * est journalisée avec sa cause (§19.12, R-1880). Render thread.
     */
    private static GpuDegradation gpuDegradation;

    // INV-19, ADR-133 D1 : les budgets du rendu se mesurent ici, et entrent dans l'export.
    private static final JavaMetrics METRICS = JavaMetrics.GLOBAL;
    private static final JavaMetrics.Budget RENDER_PREP = METRICS.budget("budgets.render_prep_ns", "ns");
    private static final JavaMetrics.Budget GPU_MEM = METRICS.budget("budgets.gpu_mem_bytes", "bytes");
    private static final JavaMetrics.Budget VISIBLE = METRICS.budget("budgets.max_visible_instances", "count");
    private static final JavaMetrics.Budget TRIANGLES = METRICS.budget("budgets.max_triangles_frame", "count");
    private static final JavaMetrics.Metric BACKEND = METRICS.gauge("axion.render.backend", "id");
    private static final JavaMetrics.Metric TEXTURE_BYTES = METRICS.gauge("axion.render.gpu_texture_bytes", "bytes");
    private static final JavaMetrics.Metric MESH_BYTES = METRICS.gauge("axion.render.gpu_mesh_bytes", "bytes");
    private static final JavaMetrics.Metric EVICTIONS = METRICS.counter("axion.render.gpu_evictions", "count");
    private static final JavaMetrics.Metric GPU_LEVEL = METRICS.gauge("axion.render.gpu_degradation_level", "level");
    private static final JavaMetrics.Metric GL_OBJECTS = METRICS.gauge("axion.render.gl_objects", "count");
    private static final JavaMetrics.Metric SHADER_COMPILED = METRICS.gauge("axion.render.shader.compiled", "count");
    private static final JavaMetrics.Metric SHADER_PENDING = METRICS.gauge("axion.render.shader.pending", "count");
    /** R-791 : les retenus skinnés de la dernière frame, et ceux que le plafond a laissés au repos. */
    private static final JavaMetrics.Metric SKINNED = METRICS.gauge("axion.render.skinned", "count");
    private static final JavaMetrics.Metric SKINNED_CAPPED = METRICS.counter("axion.render.skinned_capped", "count");
    /**
     * R-742 : les sommets skinnés sur le CPU à la dernière frame — par le backend vanilla, ou par le natif quand
     * {@code skinning} y est à Q-0 (ADR-192 D3) —, et les retenus que {@code render.vanilla_max_skinned_vertices}
     * a laissés au repos.
     */
    private static final JavaMetrics.Metric VANILLA_SKINNED_VERTICES =
            METRICS.gauge("axion.render.vanilla_skinned_vertices", "count");
    private static final JavaMetrics.Metric VANILLA_SKINNED_CAPPED =
            METRICS.counter("axion.render.vanilla_skinned_capped", "count");
    // C-77 (ADR-192 D2) : les niveaux en vigueur et les changements qu'a décidés le gouverneur.
    private static final JavaMetrics.Metric SKINNING_LEVEL = METRICS.gauge("axion.quality.skinning_level", "level");
    private static final JavaMetrics.Metric LIGHTING_LEVEL = METRICS.gauge("axion.quality.lighting_level", "level");
    private static final JavaMetrics.Metric DEFORMATION_LEVEL =
            METRICS.gauge("axion.quality.deformation_level", "level");
    private static final JavaMetrics.Metric RENDER_DEPTH = METRICS.gauge("axion.quality.render_depth", "count");
    private static final JavaMetrics.Metric QUALITY_CHANGES = METRICS.counter("axion.quality.changes", "count");
    private static final JavaMetrics.Metric SHADER_REFUSED = METRICS.gauge("axion.render.shader.refused", "count");
    private static final JavaMetrics.Metric SHADER_CACHE_HITS = METRICS.gauge("axion.render.shader.cache_hits", "count");
    private static final JavaMetrics.Metric SHADER_CACHE_MISSES =
            METRICS.gauge("axion.render.shader.cache_misses", "count");
    // §31.1, ADR-146 §2 : le temps GPU des passes du backend natif ; nul hors de lui (R-741).
    private static final JavaMetrics.Metric GPU_OPAQUE_NS = METRICS.gauge("axion.render.gpu_opaque_ns", "ns");
    private static final JavaMetrics.Metric GPU_TRANSLUCENT_NS =
            METRICS.gauge("axion.render.gpu_translucent_ns", "ns");
    private static final JavaMetrics.Metric GPU_TIMINGS_DROPPED =
            METRICS.gauge("axion.render.gpu_timings_dropped", "count");

    /** Plafonds des budgets du rendu, lus à la création du cache d'assets ; zéro : aucun. */
    private static long renderPrepLimit;
    private static long visibleLimit;
    private static long trianglesLimit;

    /** Temps CPU des passes d'AXION à la frame courante, en nanosecondes. */
    private static long framePrepNanos;

    /** Vrai dès qu'une frame a été mesurée : la première n'a pas de précédente à publier. */
    private static boolean frameMeasured;

    private AxionRenderPass() {}

    /**
     * Relevé d'une passe opaque, pour le banc de rendu (ADR-126).
     *
     * @param assemblies assemblies à dessiner
     * @param withAsset celles dont l'asset était prêt ; les autres ont reçu la boîte de repli
     */
    public record FrameStats(int assemblies, int withAsset) {

        static FrameStats of(List<RenderBackend.Assembly> assemblies) {
            int ready = 0;
            for (RenderBackend.Assembly assembly : assemblies) {
                if (assembly.asset() != null) {
                    ready++;
                }
            }
            return new FrameStats(assemblies.size(), ready);
        }
    }

    /**
     * Coupe ou rétablit toutes les passes d'AXION. Le banc de rendu compare ainsi une même scène
     * avec et sans elles (T-470, ADR-126) ; rien d'autre ne l'appelle.
     *
     * @param enabled faux pour qu'AXION ne dessine plus rien
     */
    public static void setPassesEnabled(boolean enabled) {
        RenderSystem.assertOnRenderThread();
        passesEnabled = enabled;
    }

    /**
     * Fait échouer, ou non, la compilation des shaders du backend natif aux choix de backend
     * suivants. Le banc de rendu vérifie ainsi la bascule de R-761 (T-479) ; rien d'autre ne
     * l'appelle.
     *
     * @param failing vrai pour que la compilation échoue
     */
    public static void forceShaderFailure(boolean failing) {
        NativeShaders.forceFailure(failing);
    }

    /**
     * Fait échouer, ou non, les variantes de shader compilées à la demande qui suivent. Le banc de
     * rendu vérifie ainsi qu'un tel échec fait basculer sur vanilla (R-761) ; rien d'autre ne
     * l'appelle.
     *
     * @param failing vrai pour qu'elles échouent
     */
    public static void forceShaderVariantFailure(boolean failing) {
        NativeShaders.forceVariantFailure(failing);
    }

    /**
     * Oublie la variante des surfaces découpées du backend natif : sa prochaine demande la remet en
     * service, relue du cache ou compilée. Le banc de rendu mesure ainsi une mise en service à la
     * demande sur une scène établie (T-904) ; rien d'autre ne l'appelle.
     *
     * @param fromCache vrai pour qu'elle soit relue du cache binaire, faux pour qu'elle se compile
     * @return vrai si le natif est actif et qu'elle était prête
     */
    public static boolean forgetCutoutShaderVariant(boolean fromCache) {
        RenderSystem.assertOnRenderThread();
        return backend instanceof NativeGlBackend natif && natif.forgetCutout(fromCache);
    }

    /**
     * Compile, ou non, les variantes à la demande qui suivent comme sans compilation parallèle. Le
     * banc de rendu mesure ainsi ce chemin (T-904) ; rien d'autre ne l'appelle.
     *
     * @param serial vrai pour une variante par frame, dont l'état se lit à la frame suivante
     */
    public static void forceSerialShaderCompile(boolean serial) {
        NativeShaders.forceSerial(serial);
    }

    /**
     * {@return le temps, en nanosecondes, que les variantes à la demande du natif ont pris au render
     * thread à sa dernière frame ; 0 sans natif} Relevé par le banc de rendu (T-904).
     */
    public static long nativeShaderPollNanos() {
        RenderSystem.assertOnRenderThread();
        return backend instanceof NativeGlBackend natif ? natif.lastShaderPollNanos() : 0L;
    }

    /**
     * {@return le temps CPU, en nanosecondes, que les passes d'AXION ont pris à la frame en cours ou
     * qui vient de finir} Il se remet à zéro au premier stage de la frame suivante : lu au début d'une
     * frame, il est celui de la précédente. Relevé par le banc de rendu (T-904).
     */
    public static long framePrepNanos() {
        RenderSystem.assertOnRenderThread();
        return framePrepNanos;
    }

    /**
     * Les programmes du backend natif, tels que le banc de rendu les relève (T-512, T-905).
     *
     * @param cacheHits programmes relus du cache binaire
     * @param cacheMisses programmes cherchés au cache, absents, illisibles ou refusés
     * @param compiled programmes compilés depuis leurs sources
     * @param onDemand variantes mises en service à la demande
     * @param pending variantes en attente de compilation
     * @param refused variantes au-delà de la borne
     * @param cutoutReady vrai si la variante des surfaces découpées est prête
     */
    public record ShaderStats(
            int cacheHits, int cacheMisses, int compiled, int onDemand, int pending, int refused, boolean cutoutReady) {}

    /** {@return les appels de dessin de la dernière frame du backend natif, ou -1 sous un autre (T-477)} */
    public static int nativeDrawCalls() {
        return backend instanceof NativeGlBackend active ? active.lastDrawCalls() : -1;
    }

    /** La dernière dégradation du budget GPU, dont la cause explique le palier en place. */
    private static GpuDegradation.Transition lastGpuDegradation;

    /**
     * {@return le palier du budget GPU hors du nominal, avec la cause du dernier cran pris (R-820), ou vide}
     *
     * @param texts la langue
     */
    static Optional<String> gpuDegraded(Texts texts) {
        if (gpuDegradation == null || appliedGpuLevel() == GpuDegradation.Level.NOMINAL) {
            return Optional.empty();
        }
        return Optional.of(texts.get("axion.diag.gpu.tier", appliedGpuLevel())
                + (forcedGpuLevel != null ? texts.get("axion.diag.gpu.forced") : lastGpuDegradation == null ? ""
                        : texts.get("axion.diag.gpu.transition", lastGpuDegradation.describe(texts))));
    }

    /** {@return les octets des maillages d'AXION sur le GPU, ou 0 sans backend} */
    static long meshBytes() {
        return backend == null ? 0 : backend.gpuBytes() - deformBytes();
    }

    /** {@return les octets que le champ de déformation tient au GPU, ou 0 hors du backend natif} */
    static long deformBytes() {
        return backend instanceof NativeGlBackend natif ? natif.deformBytes() : 0;
    }

    /** Palier de la tenue du budget GPU imposé par le banc de rendu (T-484) ; {@code null} hors essai. */
    private static GpuDegradation.Level forcedGpuLevel;

    /** {@return le palier appliqué : celui qu'impose le banc, sinon celui de la tenue du budget} */
    private static GpuDegradation.Level appliedGpuLevel() {
        return forcedGpuLevel != null ? forcedGpuLevel : gpuDegradation.level();
    }

    /**
     * Impose un palier de la tenue du budget GPU (banc de rendu, T-484) : ses effets — LOD forcé, mips de
     * textures retirés — s'appliquent comme s'il avait été atteint. {@code null} rend le palier à la tenue.
     *
     * @param level palier imposé, ou {@code null}
     */
    public static void forceGpuLevel(GpuDegradation.Level level) {
        forcedGpuLevel = level;
    }

    /** {@return les octets des textures d'AXION sur le GPU, ou 0 sans cache} */
    public static long textureBytes() {
        return meshes == null ? 0 : meshes.textureBytes();
    }

    /** {@return les triangles des dessins de la dernière frame} */
    public static long lastTriangles() {
        return lastTriangles;
    }

    /** {@return {@code budgets.max_triangles_frame} et {@code budgets.max_visible_instances}, lus au démarrage} */
    public static long[] frameLimits() {
        return new long[] {trianglesLimit, visibleLimit};
    }

    /** {@return vrai si le backend natif dessine par le chemin indirect (GL 4.3, R-782)} */
    public static boolean nativeIndirect() {
        return backend instanceof NativeGlBackend active && active.indirect();
    }

    /** {@return ce que le contexte dit du chemin indirect, ou {@code null} sans backend natif} */
    public static String indirectSupport() {
        return backend instanceof NativeGlBackend ? NativeGlBackend.indirectSupport() : null;
    }

    /** {@return vrai si le backend natif est actif et que le contexte offre le chemin indirect (GL 4.3)} */
    public static boolean indirectAvailable() {
        return backend instanceof NativeGlBackend && NativeGlBackend.indirectAvailable();
    }

    /**
     * Prend ou quitte le chemin indirect du backend natif (banc de rendu, T-907). Sans effet sous un autre
     * backend ; sans GL 4.3, il reste quitté.
     *
     * @param wanted vrai pour le prendre
     */
    public static void setNativeIndirect(boolean wanted) {
        if (backend instanceof NativeGlBackend active) {
            active.setIndirect(wanted);
        }
    }

    /**
     * Force le repli UBO des palettes d'os, ou rend le TBO (banc de rendu, T-541, H-04). Sans effet sous un
     * autre backend.
     *
     * @param wanted vrai pour l'UBO paginé
     */
    public static void setPaletteUbo(boolean wanted) {
        if (backend instanceof NativeGlBackend active) {
            active.palettes().forceUbo(wanted);
        }
    }

    /** {@return vrai si la dernière table des palettes d'os a été lue par pages d'UBO} */
    public static boolean paletteUbo() {
        return backend instanceof NativeGlBackend active && active.palettes().ubo();
    }

    /**
     * {@return le gouverneur de qualité du client} La commande client le lit et le force ; le banc de rendu force un
     * niveau pour juger ce qu'il vaut. Render thread.
     */
    public static QualityController quality() {
        return QUALITY;
    }

    /** {@return {@code render.vanilla_max_skinned_vertices}, tel que lu au choix du backend (R-742)} */
    public static long vanillaMaxSkinnedVertices() {
        return vanillaMaxSkinnedVertices;
    }

    /** {@return le seuil d'instancing du backend natif, ou -1 sous un autre} */
    public static int instancingThreshold() {
        return backend instanceof NativeGlBackend active ? active.instancingThreshold() : -1;
    }

    /**
     * Règle le seuil d'instancing du backend natif (banc de rendu, T-478) : un seuil plus grand que toute
     * série force le chemin non instancié. Sans effet sous un autre backend.
     *
     * @param threshold taille minimale d'une série instanciée
     */
    public static void setInstancingThreshold(int threshold) {
        if (backend instanceof NativeGlBackend active) {
            active.setInstancingThreshold(threshold);
        }
    }

    /** {@return les programmes du backend natif actif, ou {@code null} s'il ne l'est pas} */
    public static ShaderStats nativeShaderStats() {
        RenderSystem.assertOnRenderThread();
        if (!(backend instanceof NativeGlBackend natif)) {
            return null;
        }
        NativeShaders.Stats stats = natif.shaderStats();
        return new ShaderStats(stats.cacheHits(), stats.cacheMisses(), stats.compiled(), stats.onDemand(),
                stats.pending(), stats.refused(), natif.cutoutState() == ShaderVariants.State.READY);
    }

    /** {@return le relevé de la dernière passe opaque} */
    public static FrameStats lastFrame() {
        RenderSystem.assertOnRenderThread();
        return lastFrame;
    }

    /** {@return le backend actif, ou {@code null} tant qu'aucun n'a été choisi} */
    public static BackendSelection.Kind activeBackend() {
        RenderSystem.assertOnRenderThread();
        return backend == null ? null : backend.kind();
    }

    /** {@return le nombre de choix de backend depuis le lancement : chacun en démarre un neuf} */
    public static int backendStarts() {
        RenderSystem.assertOnRenderThread();
        return backendStarts;
    }

    /**
     * {@return les objets GL que le backend natif tient en vie — zéro quand il n'est pas actif}
     * Le banc de rendu vérifie ainsi qu'une bascule ne laisse rien derrière elle (T-492).
     */
    public static int nativeGlObjects() {
        return NativeGlObjects.live();
    }

    /** {@return les fermetures du backend natif depuis le lancement} */
    public static int nativeCloses() {
        return NativeGlObjects.closes();
    }

    /** {@return les objets GL que la dernière fermeture du backend natif a laissés en vie : 0 attendu} */
    public static int nativeGlObjectsLeftAtLastClose() {
        return NativeGlObjects.leftAtLastClose();
    }

    /** {@return les overlays de debug, que la commande client allume et éteint} */
    static DebugOverlays overlays() {
        return OVERLAYS;
    }

    /**
     * Allume ou éteint un overlay de debug : le banc de rendu, qui n'a pas de commande à taper. Render
     * thread.
     *
     * @param overlay l'overlay
     * @param on vrai pour l'allumer
     */
    public static void setOverlay(DebugOverlays.Overlay overlay, boolean on) {
        OVERLAYS.set(overlay, on);
        followImpacts();
    }

    /** ADR-249 : la traînée d'impacts ne garde rien quand son overlay est éteint (R-2280). */
    private static void followImpacts() {
        dev.axion.debug.ImpactTrail.SHARED.enable(OVERLAYS.isOn(DebugOverlays.Overlay.IMPACTS));
    }

    /**
     * {@return ce que le culling a décidé d'une assembly à la dernière frame — son niveau de détail si elle
     * est retenue, -1 si elle est écartée —, ou {@code null} si elle n'était pas candidate} Seulement quand
     * {@code lod} ou {@code culling} est allumé (R-2280) ; le banc de rendu le lit (T-475, T-906).
     *
     * @param entity l'assembly
     */
    public static Integer decisionOf(AxionEntity entity) {
        return FRAME_DECISIONS.get(entity);
    }

    /**
     * Allume ou éteint tous les overlays de debug implémentés : le banc de rendu, qui n'a pas de
     * commande à taper (amendement A1 d'ADR-121). Render thread.
     *
     * @param on vrai pour les allumer
     */
    public static void setAllOverlays(boolean on) {
        for (DebugOverlays.Overlay overlay : DebugOverlays.Overlay.values()) {
            OVERLAYS.set(overlay, on);
        }
        followImpacts();
        if (!on) {
            DEBUG.reset();
        }
    }

    /** {@return les flèches de poussée de propulseur que l'overlay {@code forces} a tracées à la dernière image} */
    public static int debugThrustArrows() {
        return DEBUG.thrustDrawn();
    }

    /**
     * {@return les plages reçues au dernier tick, comptées par rang d'overlay au §31.4} Les overlays en Java seul
     * y comptent ce qu'ils ont dessiné à la dernière image : {@code network}, {@code lod} et {@code culling} leurs
     * assemblies, {@code sockets} ses sockets.
     */
    public static Map<Integer, Integer> debugRangesByOverlay() {
        Map<Integer, Integer> counts = new TreeMap<>();
        for (DebugGeometry.Range range : DEBUG.geometry().ranges()) {
            counts.merge(range.overlay(), 1, Integer::sum);
        }
        for (DebugGeometry.Range range : DEBUG.animationGeometry().ranges()) {
            counts.merge(range.overlay(), 1, Integer::sum);
        }
        if (DEBUG.networkDrawn() > 0) {
            counts.merge(DebugOverlays.Overlay.NETWORK.rank(), DEBUG.networkDrawn(), Integer::sum);
        }
        if (DEBUG.lodDrawn() > 0) {
            counts.merge(DebugOverlays.Overlay.LOD.rank(), DEBUG.lodDrawn(), Integer::sum);
        }
        if (DEBUG.cullingDrawn() > 0) {
            counts.merge(DebugOverlays.Overlay.CULLING.rank(), DEBUG.cullingDrawn(), Integer::sum);
        }
        if (DEBUG.socketsDrawn() > 0) {
            counts.merge(DebugOverlays.Overlay.SOCKETS.rank(), DEBUG.socketsDrawn(), Integer::sum);
        }
        if (DEBUG.clustersDrawn() > 0) {
            counts.merge(DebugOverlays.Overlay.CLUSTERS.rank(), DEBUG.clustersDrawn(), Integer::sum);
        }
        if (DEBUG.trajectoryDrawn() > 0) {
            counts.merge(DebugOverlays.Overlay.TRAJECTORY.rank(), DEBUG.trajectoryDrawn(), Integer::sum);
        }
        if (DEBUG.railsDrawn() > 0) {
            counts.merge(DebugOverlays.Overlay.RAILS.rank(), DEBUG.railsDrawn(), Integer::sum);
        }
        if (DEBUG.supportsDrawn() > 0) {
            counts.merge(DebugOverlays.Overlay.SUPPORTS.rank(), DEBUG.supportsDrawn(), Integer::sum);
        }
        if (DEBUG.forcesDrawn() > 0) {
            counts.merge(DebugOverlays.Overlay.FORCES.rank(), DEBUG.forcesDrawn(), Integer::sum);
        }
        if (DEBUG.legsDrawn() > 0) {
            counts.merge(DebugOverlays.Overlay.LEGS.rank(), DEBUG.legsDrawn(), Integer::sum);
        }
        if (DEBUG.seatsDrawn() > 0) {
            counts.merge(DebugOverlays.Overlay.SEATS.rank(), DEBUG.seatsDrawn(), Integer::sum);
        }
        if (DEBUG.sensorsDrawn() > 0) {
            counts.merge(DebugOverlays.Overlay.SENSORS.rank(), DEBUG.sensorsDrawn(), Integer::sum);
        }
        DEBUG.damageDrawn().forEach((overlay, count) -> counts.merge(overlay.rank(), count, Integer::sum));
        return counts;
    }

    /**
     * Chargement d'un monde client : le backend sera choisi de nouveau à sa première frame
     * (R-1490), quand un mod de shaders sait dire si son pack est en usage.
     *
     * @param event chargement d'un niveau
     */
    @SubscribeEvent
    public static void onLevelLoad(LevelEvent.Load event) {
        if (event.getLevel().isClientSide()) {
            closeBackend();
            nativeRefused = false;
            failed = false;
        }
    }

    /**
     * Dessine chaque passe à son stage (R-1570) : OPAQUE, CUTOUT et EMISSIVE à
     * {@code AFTER_ENTITIES}, TRANSLUCENT à {@code AFTER_TRANSLUCENT_BLOCKS}, DEBUG à
     * {@code AFTER_PARTICLES}.
     *
     * @param event étape du rendu du niveau
     */
    @SubscribeEvent
    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (failed || !passesEnabled) {
            return;
        }
        RenderSystem.assertOnRenderThread();
        RenderLevelStageEvent.Stage stage = event.getStage();
        if (stage == RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            // Premier stage de la frame : le temps de la précédente se publie (INV-19).
            if (frameMeasured) {
                RENDER_PREP.report(framePrepNanos, renderPrepLimit);
                QUALITY.observe(framePrepNanos, lastTriangles, System.nanoTime()).ifPresent(AxionRenderPass::journal);
            }
            framePrepNanos = 0;
            frameMeasured = true;
            long started = System.nanoTime();
            selectIfNeeded(event);
            renderSurfaces(event, false);
            framePrepNanos += System.nanoTime() - started;
        } else if (stage == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            long started = System.nanoTime();
            renderSurfaces(event, true);
            framePrepNanos += System.nanoTime() - started;
        } else if (stage == RenderLevelStageEvent.Stage.AFTER_PARTICLES && (OVERLAYS.mask() != 0L || DEBUG.counted())) {
            // Éteints, les overlays ne coûtent que ces deux tests (R-2280) ; l'image qui suit l'extinction efface leurs comptes.
            long started = System.nanoTime();
            renderDebug(event);
            framePrepNanos += System.nanoTime() - started;
        }
    }

    /**
     * Passes OPAQUE, CUTOUT et EMISSIVE (§19.10, passes 1, 2 et 5), ou passe TRANSLUCENT (passe 4).
     *
     * @param translucent vrai pour la passe 4
     */
    private static void renderSurfaces(RenderLevelStageEvent event, boolean translucent) {
        Minecraft minecraft = Minecraft.getInstance();
        // La passe opaque culle (C-64) ; la translucide de la même frame dessine ce qu'elle a retenu.
        List<RenderBackend.Assembly> assemblies =
                translucent ? frameAssemblies : cull(event, minecraft, assemblies(minecraft.level, true));
        if (!translucent) {
            assemblies = withLinks(assemblies, event.getCamera().getPosition(), event.getPartialTick());
            frameAssemblies = assemblies;
            lastFrame = FrameStats.of(assemblies);
            reportFrame(assemblies);
            channels(assemblies, event.getPartialTick());
        }
        if (assemblies.isEmpty()) {
            return;
        }
        // R-1503 : en développement, l'état GL est relevé autour de la passe — après que son garde
        // (R-1502) a rendu celui qu'elle a trouvé.
        GlStateCheck.Snapshot before = GlStateCheck.ENABLED ? GlStateCheck.before() : null;
        GlStateGuard guard = GlStateGuard.open(event.getStage());
        try {
            if (backend == null) {
                backend = select();
            }
            RenderBackend.Frame frame = frame(event, minecraft, assemblies);
            if (translucent) {
                backend.renderTranslucent(frame);
            } else {
                enforceGpuBudget();
                prepareDeformation(assemblies, event.getCamera().getPosition(), minecraft);
                backend.renderOpaque(frame);
                // ADR-213 D8 : après les surfaces opaques, avant l'eau, la profondeur des masques d'eau.
                List<boolean[]> masks = waterMasks(assemblies);
                if (masks != null) {
                    VanillaConsumerBackend.drawWaterMasks(frame, masks);
                }
            }
        } catch (RuntimeException failure) {
            failed = true;
            LOGGER.error("AXION : passe de rendu désactivée après une erreur", failure);
        } finally {
            guard.restore();
            if (before != null) {
                GlStateCheck.after(translucent ? "TRANSLUCENT" : "OPAQUE", before);
            }
        }
        // R-761 : un shader compilé à la demande et refusé par le pilote fait basculer sur vanilla,
        // jusqu'au prochain rechargement des ressources ou au prochain monde.
        String refused = backend == null ? null : backend.failure();
        if (refused != null) {
            LOGGER.error("AXION : shaders du backend natif refusés, bascule sur vanilla (E-4001) — {}", refused);
            closeBackend();
            nativeRefused = true;
            backend = select();
        }
    }

    /**
     * C-68 : la déformation de la frame — le niveau de chaque assembly par sa taille apparente (R-1250, R-1251), son bloc
     * d'enregistrements de région, et les pages sales que le GPU reçoit (R-1240) —, avant que le backend ne dessine.
     */
    private static void prepareDeformation(List<RenderBackend.Assembly> assemblies, Vec3 camera, Minecraft minecraft) {
        AxionRuntime runtime = RuntimeAccess.get();
        int size = assemblies.size();
        List<AxionEntity> entities = new ArrayList<>(size);
        List<dev.axion.render.DeformAsset> regions = new ArrayList<>(size);
        List<dev.axion.render.MorphAsset> morphs = new ArrayList<>(size);
        float[] distances = new float[size];
        float[] pixels = new float[size];
        int[] floors = new int[size];
        // R-840 : un niveau que le joueur ou un mod impose l'emporte sur celui que demande une definition.
        boolean imposed = QUALITY.forced(QualitySubsystem.DEFORMATION).isPresent();
        float height = minecraft.getWindow().getHeight();
        float focal = Math.abs(RenderSystem.getProjectionMatrix().m11());
        for (int rank = 0; rank < size; rank++) {
            RenderBackend.Assembly assembly = assemblies.get(rank);
            AxionEntity entity = assembly.entity();
            entities.add(entity);
            Rig known = assembly.asset() == null || runtime == null ? null : known(runtime, entity);
            regions.add(known == null ? null : DeformClient.assetOf(assembly.asset(), () -> known.source().a3d()));
            morphs.add(known == null ? null : DeformClient.morphsOf(assembly.asset(), known.morphs()));
            floors[rank] = known == null || imposed ? 0 : known.deformFloor();
            Vec3 center = entity.getBoundingBox().getCenter();
            float distance = (float) center.distanceTo(camera);
            float radius = (float) (0.5 * Math.sqrt(entity.getBoundingBox().getXsize() * entity.getBoundingBox().getXsize()
                    + entity.getBoundingBox().getYsize() * entity.getBoundingBox().getYsize()
                    + entity.getBoundingBox().getZsize() * entity.getBoundingBox().getZsize()));
            distances[rank] = distance;
            pixels[rank] = dev.axion.render.DeformLod.projectedPx(height, focal, radius, distance);
        }
        java.util.Set<Integer> present = new java.util.HashSet<>();
        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (entity instanceof AxionEntity assembly && !assembly.isRemoved()) {
                present.add(dev.axion.forge.AssemblyRuntime.handleIndexOf(assembly));
            }
        }
        DeformClient.prepare(entities, regions, morphs, distances, pixels, present, backend instanceof VanillaConsumerBackend,
                QUALITY.level(QualitySubsystem.DEFORMATION).value(), floors);
        for (RenderBackend.Assembly assembly : assemblies) {
            if (assembly.skin() != null) {
                assembly.skin().shape(DeformClient.shapeOf(assembly.entity()));
            }
        }
        QUALITY.deformationShown(DeformClient.shown() > 0);
    }

    /**
     * Tient {@code budgets.gpu_mem_bytes} avant la passe opaque, après que la frame a demandé ses
     * assets : textures des deux backends et maillages du natif (R-750, ADR-133 D3).
     */
    private static void enforceGpuBudget() {
        if (meshes == null) {
            return;
        }
        RenderBackend current = backend;
        lastResidency = meshes.enforceBudget(current::gpuBytes, current::evict);
        // INV-19 : la mémoire tenue, et un dépassement par frame qui a dû décharger, ou n'a pas pu.
        GPU_MEM.consumed().set(lastResidency.bytes());
        if (lastResidency.exceeded()) {
            GPU_MEM.overruns().increment();
        }
        EVICTIONS.add(lastResidency.evicted());
        TEXTURE_BYTES.set(meshes.textureBytes());
        MESH_BYTES.set(meshBytes());
        // R-840 : un niveau forcé ne se baisse pas ; le palier ne rendrait rien, et se passe.
        long deformation = QUALITY.forced(QualitySubsystem.DEFORMATION).isPresent() ? 0 : DeformClient.reclaimable();
        GpuDegradation.Transition transition = gpuDegradation.observe(lastResidency, deformation, System.nanoTime());
        if (transition != null) {
            if (transition.degrades()) {
                lastGpuDegradation = transition;
                LOGGER.warn("AXION : {}", transition.describe());
            } else {
                LOGGER.info("AXION : {}", transition.describe());
            }
        }
        GPU_LEVEL.set(gpuDegradation.level().ordinal());
        // R-750, LOD forcé : le palier décale le LOD de la frame et retire des mips aux textures d'AXION.
        meshes.setMipSkip(appliedGpuLevel().mipSkip());
        QUALITY.squeezeDeformation(forcedGpuLevel != null
                ? forcedGpuLevel == GpuDegradation.Level.DEFORMATION
                : gpuDegradation.squeezesDeformation());
    }

    /**
     * Publie ce que la frame dessine (INV-19, ADR-133 D1) : ses instances, les triangles des
     * maillages de leurs assets — la boîte de repli d'un asset absent n'y compte pas —, le backend,
     * les objets GL vivants et l'état des shaders du natif.
     */
    private static void reportFrame(List<RenderBackend.Assembly> assemblies) {
        // Les triangles des dessins montrés à cette frame, au niveau de détail choisi : ni ceux des autres niveaux,
        // ni ceux des meshes qu'aucun dessin ne désigne, ni ceux des dessins cachés (pistes, actions, crans).
        long triangles = 0;
        for (RenderBackend.Assembly assembly : assemblies) {
            if (assembly.asset() != null) {
                for (int rank = 0; rank < assembly.draws().size(); rank++) {
                    if (!NodeLooks.hidden(assembly.looks(), rank)) {
                        int mesh = DeformClient.drawnMesh(assembly.entity(), assembly.draws().get(rank).mesh());
                        triangles += assembly.asset().mesh().meshes().get(mesh).indexCount() / 3;
                    }
                }
            }
        }
        lastTriangles = triangles;
        VISIBLE.report(assemblies.size(), visibleLimit);
        TRIANGLES.report(triangles, trianglesLimit);
        BACKEND.set(backend == null ? 0 : backend.kind() == BackendSelection.Kind.NATIVE ? 2 : 1);
        GL_OBJECTS.set(NativeGlObjects.live());
        SKINNING_LEVEL.set(QUALITY.level(QualitySubsystem.SKINNING).value());
        LIGHTING_LEVEL.set(QUALITY.level(QualitySubsystem.LIGHTING).value());
        DEFORMATION_LEVEL.set(QUALITY.level(QualitySubsystem.DEFORMATION).value());
        RENDER_DEPTH.set(QUALITY.renderDepth());
        if (backend instanceof NativeGlBackend natif) {
            NativeShaders.Stats stats = natif.shaderStats();
            SHADER_COMPILED.set(stats.compiled());
            SHADER_PENDING.set(stats.pending());
            SHADER_REFUSED.set(stats.refused());
            SHADER_CACHE_HITS.set(stats.cacheHits());
            SHADER_CACHE_MISSES.set(stats.cacheMisses());
        }
        DeformClient.report(backend instanceof NativeGlBackend natif ? natif : null);
        GpuPassTimings timings = backend instanceof NativeGlBackend natif ? natif.gpuTimings() : null;
        GPU_OPAQUE_NS.set(timings == null ? 0 : timings.lastNanos(GpuPassTimings.Pass.OPAQUE));
        GPU_TRANSLUCENT_NS.set(timings == null ? 0 : timings.lastNanos(GpuPassTimings.Pass.TRANSLUCENT));
        GPU_TIMINGS_DROPPED.set(timings == null ? 0 : timings.dropped());
    }

    /**
     * {@return le dernier temps GPU connu d'une passe du backend natif, en nanosecondes ; -1 hors de
     * lui} Le banc de rendu le juge (ADR-146 §2).
     */
    public static long gpuPassNanos(GpuPassTimings.Pass pass) {
        return backend instanceof NativeGlBackend natif ? natif.gpuTimings().lastNanos(pass) : -1;
    }

    /**
     * {@return les textures d'AXION vivantes sur le GPU : téléversées, pas encore fermées} Le banc
     * de rendu les compte à chaque bascule de backend (T-481).
     */
    public static int liveTextures() {
        return AxionTexture.live();
    }

    /** {@return ce que la tenue du budget GPU a fait à la dernière frame} */
    public static MeshCache.Residency lastResidency() {
        return lastResidency;
    }

    /**
     * {@return ce que le culling a décidé d'une assembly à la dernière frame : son niveau de détail si elle est
     * retenue, -1 si elle est écartée, ou {@code null} si elle n'était pas candidate} Rempli seulement quand
     * {@code lod} ou {@code culling} est allumé.
     *
     * @param entity l'assembly
     */
    static Integer cullingDecision(AxionEntity entity) {
        return FRAME_DECISIONS.get(entity);
    }

    /** Passe DEBUG (§19.10, passe 6) : les overlays allumés, après le reste du niveau. */
    private static void renderDebug(RenderLevelStageEvent event) {
        DEBUG.beginFrame(OVERLAYS.mask() != 0L);
        if (OVERLAYS.mask() == 0L) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        // ADR-249 : la déformation, les parts, les zones et les impacts se placent sur les nodes de l'asset.
        List<RenderBackend.Assembly> assemblies =
                assemblies(minecraft.level, DebugDamageDraw.needsAssets(OVERLAYS));
        if (assemblies.isEmpty()) {
            return;
        }
        GlStateCheck.Snapshot before = GlStateCheck.ENABLED ? GlStateCheck.before() : null;
        GlStateGuard guard = GlStateGuard.open(event.getStage());
        try {
            DEBUG.draw(frame(event, minecraft, assemblies));
        } catch (RuntimeException failure) {
            disableOverlays(failure);
        } finally {
            guard.restore();
            if (before != null) {
                GlStateCheck.after("DEBUG", before);
            }
        }
    }

    /**
     * {@return les régions de déformation de l'asset d'une assembly, ou {@code null} : pas d'asset chargé, ou pas de
     * région} Ce que les overlays de la déformation placent (ADR-249).
     */
    static dev.axion.render.DeformGeometry deformGeometryOf(RenderBackend.Assembly assembly) {
        AxionRuntime runtime = RuntimeAccess.get();
        Rig known = assembly.asset() == null || runtime == null ? null : known(runtime, assembly.entity());
        dev.axion.render.DeformAsset regions =
                known == null ? null : DeformClient.assetOf(assembly.asset(), () -> known.source().a3d());
        return regions == null ? null : regions.geometry();
    }

    /** {@return le parent de chaque node de l'asset d'une assembly, -1 pour une racine, ou {@code null}} */
    static int[] nodeParentsOf(AxionEntity entity) {
        AxionRuntime runtime = RuntimeAccess.get();
        Rig known = runtime == null ? null : known(runtime, entity);
        return known == null ? null : known.parents();
    }

    /**
     * {@return les assemblies à dessiner, avec leur asset si la passe en a besoin}
     *
     * <p>Une assembly inerte n'a pas de definition, donc rien à dessiner. La passe DEBUG ne
     * dessine que des lignes : elle ne demande pas les assets.
     */
    private static List<RenderBackend.Assembly> assemblies(ClientLevel level, boolean withAssets) {
        List<RenderBackend.Assembly> assemblies = new ArrayList<>();
        if (level == null) {
            return assemblies;
        }
        AxionRuntime runtime = withAssets ? RuntimeAccess.get() : null;
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof AxionEntity assembly && !assembly.isInert()) {
                ShownModels.Drawn<RenderAsset, Rig> drawn = withAssets ? assetOf(runtime, assembly) : null;
                RenderAsset asset = drawn == null ? null : drawn.asset();
                BodyRig rig = drawn == null || drawn.rig() == null ? null : drawn.rig().rig();
                assemblies.add(new RenderBackend.Assembly(assembly, asset, rig));
            }
        }
        return assemblies;
    }

    /** {@return les nodes racines des corps secondaires, dans l'ordre de leurs poses} */
    private static int[] bodyNodes(List<Interpolation.BodyPose> bodies) {
        int[] nodes = new int[bodies.size()];
        for (int rank = 0; rank < nodes.length; rank++) {
            nodes[rank] = bodies.get(rank).node();
        }
        return nodes;
    }

    /**
     * {@return les assemblies de la frame que le culling natif retient (C-64, ADR-154)} Seules celles
     * dont l'asset est chargé dans le natif sont candidates ; les autres — boîte de repli, asset en
     * chargement — sont toujours dessinées. Est retenue sans test ({@link RenderPrepCodec#NO_CULL}) une
     * assembly dont des corps articulés s'écartent de leur pose de repos, que l'emprise au repos de son
     * asset ne borne pas, une assembly dont l'animation compose plusieurs clips — deux couches, un fondu,
     * un poids partiel —, que la sphère balayée par chaque clip ne borne pas (ADR-157 D1), et une entité
     * marquée {@code noCulling}, que Minecraft dessine lui aussi sans la culler. Une assembly qui joue un
     * seul clip se culle par la sphère que balaient les clips de son asset. Un échec du natif coupe le
     * culling, et tout est dessiné.
     *
     * <p>Avant le culling, l'animation de chaque candidate est poussée au natif (ADR-155), et les deltas de
     * ses pistes procédurales, évalués une seule fois ici (ADR-159 D9) : il en tire les matrices de ses
     * dessins. Une assembly à pistes procédurales est retenue sans test : ses roues sortent de l'emprise au
     * repos de son asset, et un drapeau {@code NO_CULL} évite de calculer à chaque image une sphère qui les
     * contienne.
     */
    private static List<RenderBackend.Assembly> cull(
            RenderLevelStageEvent event, Minecraft minecraft, List<RenderBackend.Assembly> loaded) {
        FRAME_DECISIONS.clear();
        DEBUG.forgetAnimation();
        NativeCulling active = culling;
        List<RenderBackend.Assembly> all = withinDrawDistance(event.getCamera().getPosition(), loaded);
        if (all.isEmpty()) {
            return all;
        }
        if (active == null) {
            return looked(all, event.getPartialTick());
        }
        int[] candidates = new int[all.size()];
        int count = 0;
        for (int rank = 0; rank < all.size(); rank++) {
            RenderAsset asset = all.get(rank).asset();
            if (asset != null && asset.hasNativeHandle()) {
                candidates[count++] = rank;
            }
        }
        if (count == 0) {
            return looked(all, event.getPartialTick());
        }
        // ADR-192 D3 : les limites que les crans réduisent ; le budget d'instances n'est connu qu'avec le cache.
        QUALITY.renderLimits(maxDistance, visibleLimit);
        pushQuality(active);
        // Q-0 sous le natif : les palettes sont lues pour le CPU, comme en vanilla (ADR-192 D3).
        NativeGlBackend gpuSkinning = backend instanceof NativeGlBackend natif && !QUALITY.cpuSkinning()
                ? natif : null;
        double renderTick = ClientSnapshots.renderTick();
        float partialTick = event.getPartialTick();
        AnimationSync sync = animations;
        AxionRuntime runtime = RuntimeAccess.get();
        boolean[] posed = new boolean[count];
        boolean[] weighted = new boolean[count];
        float[][] looks = new float[count][];
        int[] biases = new int[count];
        for (int rank = 0; rank < count; rank++) {
            RenderBackend.Assembly assembly = all.get(candidates[rank]);
            Rig known = runtime == null ? null : known(runtime, assembly.entity());
            biases[rank] = effectiveRender(assembly.entity(), known).lodBiasFlags();
            ProceduralTracks.Frame frame = known == null || (known.tracks().isEmpty() && known.weights().isEmpty())
                    ? null : frameOf(assembly.entity(), partialTick, renderTick);
            ProceduralTracks.Pose pose = frame == null || known.tracks().isEmpty() ? null
                    : known.tracks().evaluate(frame, assembly.entity().trackState());
            // ADR-219 D5 : les nodes des pattes d'un marcheur, menés par la physique, avec ou sans piste.
            pose = assembly.entity().legPose(pose, renderTick, partialTick,
                    assembly.entity().position().distanceTo(event.getCamera().getPosition()));
            // ADR-174 D4 : le poids que des sources pilotent, évalué à l'image comme les pistes.
            float[] weights = frame == null || known.weights().isEmpty() ? null : known.weights().evaluate(frame);
            posed[rank] = pose != null;
            weighted[rank] = LayerWeights.partial(weights);
            looks[rank] = drawLooks(runtime, assembly, pose);
            sync.see(assembly.entity().getId(), assembly.asset().nativeIndex(), assembly.asset().nativeGeneration(),
                    assembly.entity().animationState(), pose, weights);
        }
        AnimationCommands commands = sync.flush(renderTick);
        if (commands.count() > 0) {
            int applied = active.animate(commands.bytes());
            if (applied < 0 && !animationRefusalLogged) {
                animationRefusalLogged = true;
                LOGGER.warn("AXION : commandes d'animation refusées par le natif, code {}", applied);
            }
        }
        Vec3 camera = event.getCamera().getPosition();
        float[] projection = new float[16];
        event.getProjectionMatrix().get(projection);
        Quaternionf view = event.getPoseStack().last().pose().getNormalizedRotation(new Quaternionf());
        byte[] desc = RenderPrepCodec.camera(projection, new float[] {view.x, view.y, view.z, view.w},
                minecraft.getWindow().getWidth(), minecraft.getWindow().getHeight(), (float) QUALITY.renderDistance(),
                lodBias + degradedLodBias(), 0, count,
                (int) Math.min(QUALITY.instanceCap(), Integer.MAX_VALUE));
        int[] ranks = candidates;
        float[] rotation = new float[4];
        NativeCulling.Outcome outcome = active.cull(desc, count, (buffer, offset, rank) -> {
            RenderBackend.Assembly assembly = all.get(ranks[rank]);
            AxionEntity.RenderPose pose = assembly.entity().renderPose(partialTick);
            rotation[0] = pose.rotation().x;
            rotation[1] = pose.rotation().y;
            rotation[2] = pose.rotation().z;
            rotation[3] = pose.rotation().w;
            AnimationLayers animation = assembly.entity().animationState();
            boolean animated = animation.visibleAt(renderTick);
            float[] sphere = null;
            boolean bounded;
            if (pose.bodies().isEmpty()) {
                bounded = !animated || (animation.singleClipAt(renderTick) && !weighted[rank]);
            } else {
                // ADR-157 D2 : des corps écartés de leur repos — Java unit leurs emprises, chacun à sa pose.
                // Animés de surcroît, rien ne borne leurs dessins : retenus sans test.
                BodySkeleton skeleton = animated || assembly.rig() == null
                        ? null : assembly.rig().skeleton(bodyNodes(pose.bodies()));
                sphere = skeleton == null ? null : ArticulatedBounds.of(assembly.asset().mesh(), skeleton, pose.bodies());
                bounded = sphere != null;
            }
            boolean tested = bounded && !assembly.entity().noCulling && !posed[rank];
            RenderPrepCodec.putCandidate(buffer, offset, assembly.entity().getId(), assembly.asset().nativeIndex(),
                    assembly.asset().nativeGeneration(), (tested ? 0 : RenderPrepCodec.NO_CULL) | biases[rank],
                    (float) (pose.x() - camera.x), (float) (pose.y() - camera.y), (float) (pose.z() - camera.z),
                    1f, rotation, tested ? sphere : null);
        }, renderPrepLimit, renderTick, gpuSkinning == null ? null : gpuSkinning.palettes());
        if (outcome.code() == 0
                && (OVERLAYS.isOn(DebugOverlays.Overlay.LOD) || OVERLAYS.isOn(DebugOverlays.Overlay.CULLING))) {
            for (int rank = 0; rank < count; rank++) {
                FRAME_DECISIONS.put(all.get(candidates[rank]).entity(), -1);
            }
            for (int rank = 0; rank < outcome.retained().length; rank++) {
                FRAME_DECISIONS.put(all.get(candidates[outcome.retained()[rank]]).entity(), outcome.levels()[rank]);
            }
        }
        if (outcome.code() != 0) {
            culling = null;
            LOGGER.warn("AXION : culling natif coupé après le code {}, tout est dessiné", outcome.code());
            List<RenderBackend.Assembly> drawn = new ArrayList<>(all.size());
            for (int rank = 0; rank < all.size(); rank++) {
                drawn.add(all.get(rank));
            }
            for (int rank = 0; rank < count; rank++) {
                drawn.set(candidates[rank], all.get(candidates[rank]).withLooks(looks[rank]));
            }
            return drawn;
        }
        // Chaque assembly retenue dessine le mesh du niveau que le natif a choisi (ADR-154, tranche 2b).
        RenderBackend.Assembly[] kept = all.toArray(new RenderBackend.Assembly[0]);
        for (int rank = 0; rank < count; rank++) {
            kept[candidates[rank]] = null;
        }
        int[] retained = outcome.retained();
        for (int rank = 0; rank < retained.length; rank++) {
            int at = candidates[retained[rank]];
            kept[at] = all.get(at)
                    .withMeshes(outcome.meshes()[rank], outcome.matrices()[rank],
                            gpuSkinning == null ? RenderPrepCodec.NO_PALETTE : outcome.palettes()[rank])
                    .withLooks(looks[retained[rank]]);
        }
        SKINNED_CAPPED.add(outcome.skinnedCapped());
        // ADR-155, tranche 6b : les overlays de l'animation, à la pose que cette frame vient de donner.
        try {
            DEBUG.animate(RuntimeAccess.get(), camera);
        } catch (RuntimeException failure) {
            disableOverlays(failure);
        }
        if (gpuSkinning != null) {
            SKINNED.set(outcome.skinned());
            VANILLA_SKINNED_VERTICES.set(0);
        } else {
            SKINNED.set(skinOnCpu(kept, candidates, outcome));
        }
        List<RenderBackend.Assembly> drawn = new ArrayList<>(all.size());
        for (RenderBackend.Assembly assembly : kept) {
            if (assembly != null) {
                drawn.add(assembly);
            }
        }
        return drawn;
    }

    /**
     * {@return ce qui vaut pour dessiner cette assembly : ce qu'elle règle (ADR-194), sinon sa definition (R-1785)} Sans
     * definition lisible, seul son réglage compte.
     */
    private static DefinitionRender effectiveRender(AxionEntity assembly, Rig known) {
        return assembly.view().over(known == null ? DefinitionRender.NONE : known.render());
    }

    /**
     * {@return les assemblies que leur distance de dessin laisse dessiner (R-1785, ADR-194)} La
     * distance est celle de la caméra au point le plus proche de leur boîte ; celle du joueur reste jugée par le natif,
     * la plus courte des deux l'emporte. Sans definition lisible, rien n'est écarté ici.
     */
    private static List<RenderBackend.Assembly> withinDrawDistance(Vec3 camera, List<RenderBackend.Assembly> all) {
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null) {
            return all;
        }
        boolean decisions = OVERLAYS.isOn(DebugOverlays.Overlay.LOD) || OVERLAYS.isOn(DebugOverlays.Overlay.CULLING);
        List<RenderBackend.Assembly> near = new ArrayList<>(all.size());
        for (RenderBackend.Assembly assembly : all) {
            Rig known = known(runtime, assembly.entity());
            if (!effectiveRender(assembly.entity(), known).hides(assembly.entity().getBoundingBox().distanceToSqr(camera))) {
                near.add(assembly);
            } else if (decisions) {
                FRAME_DECISIONS.put(assembly.entity(), -1);
            }
        }
        return near.size() == all.size() ? all : near;
    }

    /** {@return le biais de LOD imposé : le plus sévère du budget de préparation et de la mémoire GPU (ADR-192 D3)} */
    private static int degradedLodBias() {
        return Math.max(QUALITY.lodBias(), gpuDegradation == null ? 0 : appliedGpuLevel().lodBias());
    }

    /** Remet au natif le profil de qualité (ADR-192 D6), à son changement et à chaque nouveau contexte. */
    private static void pushQuality(NativeCulling target) {
        QualityProfile profile = QUALITY.profile();
        if (target == qualityTarget && profile.equals(qualitySent)) {
            return;
        }
        int code = target.quality(profile.encode());
        if (code != NativeBridge.OK && !qualityRefusalLogged) {
            qualityRefusalLogged = true;
            LOGGER.warn("AXION : profil de qualité refusé par le natif, code {}", code);
        }
        qualityTarget = target;
        qualitySent = profile;
    }

    /** Journalise un changement de qualité avec sa cause (C-77 point 3, R-1880). */
    private static void journal(QualityChange change) {
        QUALITY_CHANGES.increment();
        if (change.degrades()) {
            LOGGER.warn("AXION : {}", change.describe());
        } else {
            LOGGER.info("AXION : {}", change.describe());
        }
    }

    /**
     * R-742 : le skinning sur le CPU — celui du backend vanilla, à l'émission, ou celui du natif à Q-0
     * (ADR-192 D3) —, jusqu'à {@code render.vanilla_max_skinned_vertices} sommets par frame : les retenus les plus
     * proches d'abord, parmi ceux que le natif a dotés d'une palette ; les autres se dessinent au repos, et la
     * métrique les compte.
     *
     * @param kept les assemblies de la frame, à la place de leur candidate
     * @param candidates la place de chaque candidate parmi elles
     * @return les retenus skinnés
     */
    private static int skinOnCpu(RenderBackend.Assembly[] kept, int[] candidates, NativeCulling.Outcome outcome) {
        int[] retained = outcome.retained();
        float[][] bones = outcome.bones();
        int[] vertices = new int[retained.length];
        for (int rank = 0; rank < retained.length; rank++) {
            RenderBackend.Assembly assembly = kept[candidates[retained[rank]]];
            if (bones[rank] != null) {
                // Le champ montré est celui de la frame d'avant : la déformation se prépare une fois le tri fait.
                vertices[rank] = CpuSkinning.vertices(assembly.asset(), assembly.draws(),
                        mesh -> DeformClient.drawnMesh(assembly.entity(), mesh));
            }
        }
        boolean[] admitted = CpuSkinning.admit(vertices, outcome.distances(), vanillaMaxSkinnedVertices);
        int skinned = 0;
        long skinnedVertices = 0;
        int capped = 0;
        for (int rank = 0; rank < retained.length; rank++) {
            if (vertices[rank] == 0) {
                continue;
            }
            if (admitted[rank]) {
                int at = candidates[retained[rank]];
                kept[at] = kept[at].withSkin(new CpuSkinning(bones[rank]));
                skinned++;
                skinnedVertices += vertices[rank];
            } else {
                capped++;
            }
        }
        VANILLA_SKINNED_VERTICES.set(skinnedVertices);
        VANILLA_SKINNED_CAPPED.add(capped);
        return skinned;
    }

    private static RenderBackend.Frame frame(
            RenderLevelStageEvent event, Minecraft minecraft, List<RenderBackend.Assembly> assemblies) {
        return new RenderBackend.Frame(
                event.getPoseStack(),
                event.getCamera().getPosition(),
                event.getPartialTick(),
                minecraft.renderBuffers().bufferSource(),
                assemblies);
    }

    /**
     * Choisit le backend à la première frame d'un monde ou après un rechargement, et le choisit de
     * nouveau quand un shaderpack a été activé ou coupé depuis (R-1490), l'ancien rendant ses
     * ressources (R-744). Au stage {@code AFTER_ENTITIES} : le mod de shaders a préparé le pipeline
     * de la frame, et seul celui-ci dit si un pack est en usage — avant la première frame d'un
     * monde ou juste après un rechargement du pack, Oculus 1.8.0 répond « aucun » (bytecode de
     * {@code IrisApiV0Impl.isShaderPackInUse} : faux tant que son pipeline est nul). Aucun mod de
     * shaders n'annonce le changement : l'état se relit à chaque frame — sans mod de shaders, un
     * test de drapeau.
     */
    private static void selectIfNeeded(RenderLevelStageEvent event) {
        if (backend != null && shaderpack().inUse() == shaderpackAtSelection
                && QUALITY.requestedNative().equals(lightingAtSelection)) {
            return;
        }
        // Le natif crée et rend des objets GL : sous garde, comme une passe (R-1502, R-1503).
        GlStateCheck.Snapshot before = GlStateCheck.ENABLED ? GlStateCheck.before() : null;
        GlStateGuard guard = GlStateGuard.open(event.getStage());
        try {
            closeBackend();
            backend = select();
        } finally {
            guard.restore();
            if (before != null) {
                GlStateCheck.after("CHOIX DU BACKEND", before);
            }
        }
    }

    /** {@return la sonde de l'état du shaderpack, créée au premier besoin} */
    private static ShaderpackProbe shaderpack() {
        if (shaderpack == null) {
            boolean modPresent = false;
            for (String id : SHADER_MODS) {
                modPresent |= ModList.get().isLoaded(id);
            }
            shaderpack = ShaderpackProbe.of(modPresent, ShaderpackProbe.IRIS_API);
        }
        return shaderpack;
    }

    /**
     * Fin de tick client : géométrie des overlays de debug allumés (ADR-121) — un appel natif
     * par tick, aucun quand tous sont éteints (R-2280).
     *
     * @param event tick client
     */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || failed) {
            return;
        }
        try {
            DEBUG.tick(RuntimeAccess.get(), Minecraft.getInstance());
        } catch (RuntimeException failure) {
            disableOverlays(failure);
        }
        // ADR-246 : le champ de déformation que le natif tient, rendu au rendu une fois par tick.
        try {
            DeformFeedTick.tick(RuntimeAccess.get(), Minecraft.getInstance());
        } catch (RuntimeException failure) {
            DeformFeedTick.reset();
            LOGGER.error("AXION : le champ de déformation ne passe plus du natif au rendu", failure);
        }
    }

    /** Après une erreur, les overlays s'éteignent : la passe continue, sans eux. */
    private static void disableOverlays(RuntimeException failure) {
        for (DebugOverlays.Overlay overlay : DebugOverlays.Overlay.values()) {
            OVERLAYS.set(overlay, false);
        }
        followImpacts();
        DEBUG.reset();
        LOGGER.error("AXION : overlays de debug éteints après une erreur", failure);
    }

    /**
     * Sortie d'un monde : les handles de maillage sont rendus au natif (ADR-119 §8, R-321).
     *
     * <p>Le cache resservira au monde suivant. Quitter le jeu depuis un monde passe aussi par
     * ici ; le libérateur posé sur le runtime couvre l'arrêt du natif dans tous les cas.
     *
     * @param event déconnexion du joueur local
     */
    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        closeBackend();
        if (meshes != null) {
            meshes.releaseAll();
        }
        // Un identifiant d'entité ne vaut que pour le serveur qui l'a donné : une géométrie
        // gardée d'ici se poserait, au monde suivant, sur d'autres assemblies.
        DEBUG.reset();
        DeformClient.reset();
    }

    /**
     * {@return l'asset prêt d'une assembly, ou {@code null}}
     *
     * <p>Definition → asset → contenu publié → maillage, apparence et textures. L'asset est celui
     * que ce client a compilé, depuis ses resource packs puis ses mods (ADR-150 D3), jamais celui du
     * serveur. Chaque maillon peut manquer : runtime natif absent, definition inconnue (un client
     * distant les reçoit avec le handshake, tranche 3 d'ADR-150), modèle absent chez ce client —
     * averti une fois, R-1640 —, asset en compilation ou refusé, chargement en cours. Le backend
     * dessine alors la boîte de repli ; sauf si l'assembly dessinait déjà un modèle et que le cache le
     * tient encore : il reste à l'écran, avec ses corps, jusqu'à ce que le neuf soit prêt (CAP-33).
     */
    private static ShownModels.Drawn<RenderAsset, Rig> assetOf(AxionRuntime runtime, AxionEntity assembly) {
        if (runtime == null) {
            return null;
        }
        Definition definition = assembly.readDefinition();
        AssetRegistry assets = runtime.clientAssets();
        if (definition == null || assets == null) {
            return null;
        }
        String missing = MISSING.check(assets, definition.asset());
        if (missing != null) {
            LOGGER.warn("AXION : {}", missing);
        }
        MeshCache cache = meshCache(runtime);
        if (cache == null) {
            return null;
        }
        AssetRegistry.Published source = assets.published(definition.assetKey());
        return SHOWN.draw(assembly, definition.assetKey(), source, latest(runtime, assembly), cache);
    }

    /**
     * {@return les deltas des pistes procédurales d'une assembly à cette image (ADR-159 D9, ADR-163 D1), ou
     * {@code null} sans piste} Appelé une fois par image : l'angle de chaque roue s'y intègre. Le monde se lit au
     * bloc où l'assembly est dessinée.
     */
    private static ProceduralTracks.Pose proceduralPose(
            AxionRuntime runtime, AxionEntity entity, float partialTick, double renderTick) {
        Rig known = runtime == null ? null : known(runtime, entity);
        if (known == null || known.tracks().isEmpty()) {
            return null;
        }
        return known.tracks().evaluate(frameOf(entity, partialTick, renderTick), entity.trackState());
    }

    /**
     * ADR-217 D6.2 : les assemblies à chenilles à maillons, chacune avec ses maillons posés le long du tracé de ses
     * bandes, ou sa bande qui défile quand elle est loin. Les autres passent telles quelles.
     */
    private static List<RenderBackend.Assembly> withLinks(List<RenderBackend.Assembly> drawn, Vec3 camera,
            float partialTick) {
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null) {
            return drawn;
        }
        double renderTick = ClientSnapshots.renderTick();
        List<RenderBackend.Assembly> out = null;
        for (int rank = 0; rank < drawn.size(); rank++) {
            RenderBackend.Assembly assembly = drawn.get(rank);
            Rig known = known(runtime, assembly.entity());
            if (known == null || known.links() == null || assembly.asset() == null) {
                continue;
            }
            ProceduralTracks.Pose pose = proceduralPose(runtime, assembly.entity(), partialTick, renderTick);
            TrackLinks.Applied applied = known.links().apply(assembly.draws(), assembly.looks(), pose,
                    assembly.entity().position().distanceTo(camera));
            if (applied == null) {
                continue;
            }
            if (out == null) {
                out = new ArrayList<>(drawn);
            }
            out.set(rank, assembly.withDraws(applied.draws(), applied.looks()));
        }
        return out == null ? drawn : out;
    }

    /**
     * Remet aux canaux des mods les valeurs de leurs pistes, pour les assemblies dessinées à cette image (ADR-190 D2) :
     * le node à sa place dans la pose courante de son corps. La trame relue à la même heure n'avance pas les roues une
     * seconde fois.
     */
    private static void channels(List<RenderBackend.Assembly> drawn, float partialTick) {
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime == null) {
            return;
        }
        double renderTick = ClientSnapshots.renderTick();
        for (RenderBackend.Assembly assembly : drawn) {
            AxionEntity entity = assembly.entity();
            Rig known = known(runtime, entity);
            if (known == null || !known.tracks().hasSinks()) {
                continue;
            }
            ProceduralTracks tracks = known.tracks();
            AxionEntity.RenderPose shown = entity.renderPose(partialTick);
            for (ProceduralTracks.Sent sent : tracks.sinks(frameOf(entity, partialTick, renderTick),
                    entity.trackState())) {
                VehicleExtensions.ChannelEntry channel = VehicleExtensions.current()
                        .addonChannel(sent.channel()).orElse(null);
                SeatPlacement.Pose pose = channel == null ? null : entity.nodePoseAt(sent.node(), shown);
                if (pose != null) {
                    float[] q = pose.rotation();
                    AddonSinks.send(channel, new ChannelOutput(entity.getUUID(), entity.getId(), entity.definitionId(),
                            sent.channel(), tracks.nodeName(sent.node()), sent.value(), pose.x(), pose.y(), pose.z(),
                            q[0], q[1], q[2], q[3]));
                }
            }
        }
    }

    /**
     * {@return la trame d'une assembly à cette image, que lisent ses pistes, ses poids pilotés et ses canaux de mods}
     * L'angle de chaque roue s'y intègre depuis la trame d'avant. Le monde se lit au bloc où l'assembly est dessinée.
     */
    private static ProceduralTracks.Frame frameOf(AxionEntity entity, float partialTick, double renderTick) {
        AxionEntity.RenderPose pose = entity.renderPose(partialTick);
        List<Interpolation.WheelPose> wheels = pose.wheels();
        Level level = entity.level();
        BlockPos at = BlockPos.containing(pose.x(), pose.y(), pose.z());
        return new ProceduralTracks.Frame(wheels, entity.wheelSpin().advance(renderTick, wheels),
                pose.vehicle(), pose.variables(), entity.seatsOccupied(), renderTick * ServerClock.TICK_MILLIS / 1000.0,
                ProceduralTracks.worldTime(level.getDayTime()), level.getBrightness(LightLayer.SKY, at),
                level.getRainLevel(partialTick), entity.socketReadings(), ClientPrediction.localSeat(entity),
                entity.sensorState())
                .withParameters(() -> ProceduralTracks.ParameterValues.of(entity.parameters()))
                // ADR-204 D6 : les corps tels qu'ils sont dessinés, et les lectures que le serveur envoie.
                .withMotion(() -> entity.withWater(entity.seenMotion(pose).withEnvironment(entity.environmentHere(),
                        entity.environmentTick()).withLoads(entity.announcedLoadMasses())
                        .withMovingSurfaces(entity.movingSurfaceReadings())
                        .withLegStates(entity.currentLegs(), entity.legSpec().legs().size())),
                        deformReadings(entity))
                // ADR-208 D4 : le regard du joueur local, sans attendre le serveur.
                .withGazes(SeatAim.gazes(entity));
    }

    /**
     * {@return les lectures que le serveur envoie, et les statistiques du champ de déformation que les pistes de l'assembly
     * lisent (14.8, R-1260)}
     */
    private static Map<String, Float> deformReadings(AxionEntity entity) {
        Map<String, Float> received = entity.receivedReadings();
        AxionRuntime runtime = RuntimeAccess.get();
        Rig known = runtime == null ? null : known(runtime, entity);
        if (known == null) {
            return received;
        }
        List<String> sources = known.tracks().deformSources();
        if (sources.isEmpty()) {
            return received;
        }
        dev.axion.render.DeformAsset regions = DeformClient.preparedFor(entity) != null
                ? DeformClient.preparedFor(entity).asset() : null;
        return DeformClient.withReadings(entity, regions, sources, received);
    }

    /**
     * {@return les assemblies, chacune avec l'apparence de ses dessins} : le chemin sans culling natif, où ni les pistes
     * ni les actions (ADR-174 D3) ne doivent perdre leur effet. Les pistes s'y évaluent à l'image, sans être poussées
     * au natif.
     */
    private static List<RenderBackend.Assembly> looked(List<RenderBackend.Assembly> all, float partialTick) {
        AxionRuntime runtime = RuntimeAccess.get();
        double renderTick = ClientSnapshots.renderTick();
        List<RenderBackend.Assembly> drawn = new ArrayList<>(all.size());
        for (RenderBackend.Assembly assembly : all) {
            float[] looks = runtime == null ? null
                    : drawLooks(runtime, assembly, proceduralPose(runtime, assembly.entity(), partialTick, renderTick));
            drawn.add(looks == null ? assembly : assembly.withLooks(looks));
        }
        return drawn;
    }

    /**
     * {@return l'apparence de chaque dessin d'une assembly à cette image (ADR-163 D3, ADR-174 D3, ADR-192 D3), ou
     * {@code null} si ni ses pistes, ni ses actions, ni la qualité ne la changent} Chaque dessin hérite du nœud qui le
     * porte et de ses ancêtres. L'assembly où le joueur se trouve garde ses nodes de détail : il est dedans.
     */
    private static float[] drawLooks(AxionRuntime runtime, RenderBackend.Assembly assembly, ProceduralTracks.Pose pose) {
        dev.axion.net.NodeStates states = assembly.entity().nodeStates();
        boolean masking = QUALITY.detailsHidden() && !occupied(assembly.entity());
        if (runtime == null) {
            return null;
        }
        Rig known = known(runtime, assembly.entity());
        // ADR-213 D8 : les nodes de masque d'eau ne se dessinent jamais ; ils n'écrivent que la profondeur.
        boolean[] waterMask = known == null ? null : known.waterMask();
        boolean[] stages = known == null || known.stages() == null ? null
                : known.stages().hidden(assembly.entity()::partStage, deformLevel(assembly.entity()));
        if (((pose == null || pose.looks() == null) && states.states().isEmpty() && !masking && waterMask == null
                && stages == null)) {
            return null;
        }
        if (known == null || known.parents() == null) {
            return null;
        }
        List<Integer> nodes = new ArrayList<>(assembly.draws().size());
        for (dev.axion.asset.GeometryTransfer.Draw draw : assembly.draws()) {
            nodes.add(draw.node());
        }
        return NodeLooks.ofDraws(known.parents(), pose, states,
                dev.axion.render.WaterMaskNodes.hidden(
                        dev.axion.render.WaterMaskNodes.hidden(masking ? known.details() : null, waterMask), stages), nodes);
    }

    /**
     * {@return le niveau de déformation qui choisit les variantes de mesh de l'assembly (R-1232)} Celui de sa dernière image, la
     * frame le décide après l'apparence ; 0 quand le serveur ne déforme rien : aucun champ ne montrerait son dommage.
     */
    private static int deformLevel(AxionEntity assembly) {
        net.minecraft.client.multiplayer.ClientPacketListener listener = Minecraft.getInstance().getConnection();
        dev.axion.net.ServerHandshake server = listener == null ? null
                : dev.axion.forge.net.AxionNetwork.clientServer(listener.getConnection());
        return server != null && !server.deformationEnabled() ? 0 : DeformClient.lastLevel(assembly);
    }

    /**
     * {@return pour chaque assembly de l'image, le drapeau de masque d'eau de chacun de ses dessins (ADR-213 D8), ou
     * {@code null} pour une assembly qui n'en a pas}
     */
    private static List<boolean[]> waterMasks(List<RenderBackend.Assembly> assemblies) {
        AxionRuntime runtime = RuntimeAccess.get();
        List<boolean[]> out = new ArrayList<>(assemblies.size());
        boolean any = false;
        for (RenderBackend.Assembly assembly : assemblies) {
            Rig known = runtime == null ? null : known(runtime, assembly.entity());
            boolean[] draws = null;
            if (known != null && known.waterMask() != null) {
                List<Integer> nodes = new ArrayList<>(assembly.draws().size());
                for (dev.axion.asset.GeometryTransfer.Draw draw : assembly.draws()) {
                    nodes.add(draw.node());
                }
                draws = dev.axion.render.WaterMaskNodes.draws(known.waterMask(), known.parents(), nodes);
            }
            any |= draws != null;
            out.add(draws);
        }
        return any ? out : null;
    }

    /** {@return vrai si le joueur local est monté dans cette assembly, sur l'un de ses sièges} */
    private static boolean occupied(AxionEntity assembly) {
        Entity player = Minecraft.getInstance().player;
        return player != null && player.getRootVehicle() == assembly;
    }

    /**
     * {@return ce qu'on tire du modèle que l'assembly dessine à cette image, ou {@code null} sans} L'ancien tant qu'un
     * neuf charge (CAP-33) : pistes, poids et apparence lisent les nœuds de l'asset dessiné.
     */
    private static Rig known(AxionRuntime runtime, AxionEntity assembly) {
        Rig held = SHOWN.holding(assembly);
        return held != null ? held : latest(runtime, assembly);
    }

    /** {@return ce qu'on tire une fois d'une definition et de son conteneur compilé, ou {@code null} s'ils manquent} */
    private static Rig latest(AxionRuntime runtime, AxionEntity assembly) {
        Definition definition = assembly.readDefinition();
        AssetRegistry assets = runtime.clientAssets();
        AssetRegistry.Published source = definition == null || assets == null ? null : assets.published(definition.assetKey());
        if (source == null) {
            return null;
        }
        String key = definition.id().toString();
        Rig known = RIGS.get(key);
        if (known == null || !MeshCache.sameContent(known.source(), source)) {
            byte[] nodes = A3dSections.section(source.a3d(), "NODE");
            int rootNode = nodes == null ? -1 : AssemblyBodies.rootNodeOf(definition.root(), nodes);
            ProceduralTracks tracks = ProceduralTracks.of(definition.root(), AssemblyBodies.names(nodes),
                    note -> LOGGER.warn("AXION : {} — {}", key, note));
            LayerWeights weights = LayerWeights.of(definition.root(), note -> LOGGER.warn("AXION : {} — {}", key, note));
            dev.axion.asset.DefinitionCompiler.Summary compiled = runtime.compiledDefinition(key).orElse(null);
            TrackLinks links = compiled == null ? null : TrackLinks.of(definition.root(),
                    AssemblyBodies.names(nodes), compiled.anatomy(), note -> LOGGER.warn("AXION : {} — {}", key, note));
            known = new Rig(source, rootNode < 0 ? null : new BodyRig(nodes, rootNode), tracks, weights,
                    NodeLooks.parents(nodes), DetailNodes.of(definition.root(), AssemblyBodies.names(nodes)),
                    DefinitionRender.of(definition.root()),
                    dev.axion.render.WaterMaskNodes.of(definition.root(), AssemblyBodies.names(nodes)), links,
                    stageMeshes(definition, source.a3d(), nodes, note -> LOGGER.warn("AXION : {} — {}", key, note)),
                    dev.axion.definition.DeformRules.floor(definition.root()),
                    morphs(definition, source.a3d(), nodes, note -> LOGGER.warn("AXION : {} — {}", key, note)));
            RIGS.put(key, known);
        }
        return known;
    }

    /** {@return ce que les parts d'une definition montrent selon leur étape de dommage, ou {@code null} : rien n'en dépend} */
    private static dev.axion.render.StageMeshes stageMeshes(Definition definition, byte[] a3d, byte[] nodes,
            java.util.function.Consumer<String> note) {
        if (nodes == null || !dev.axion.render.StageMeshes.declared(definition.root())) {
            return null;
        }
        return dev.axion.render.StageMeshes.of(definition.root(), AssemblyBodies.names(nodes), NodeLooks.parents(nodes),
                dev.axion.render.DeformGeometry.parse(A3dSections.section(a3d, "DEFM"), A3dSections.section(a3d, "STRC"), nodes),
                note);
    }

    /** {@return ce qu'une definition charge des cibles de forme de son modèle (R-1261), ou {@code null} : elle n'en déclare pas} */
    private static dev.axion.render.DeformMorphs.Loaded morphs(Definition definition, byte[] a3d, byte[] nodes,
            java.util.function.Consumer<String> note) {
        List<dev.axion.render.DeformMorphs.Declared> declared =
                dev.axion.definition.DeformMorphTargets.of(definition.root());
        if (declared.isEmpty()) {
            return null;
        }
        long cap = ConfigLoader.load(Scope.CLIENT, FMLPaths.CONFIGDIR.get(), System.getProperties())
                .getInt("render.max_morph_targets_per_asset");
        return dev.axion.render.DeformMorphs.load(declared, dev.axion.render.MorphTargets.parse(A3dSections.section(a3d, "MORF")),
                dev.axion.render.DeformGeometry.parse(A3dSections.section(a3d, "DEFM"), A3dSections.section(a3d, "STRC"), nodes),
                (int) Math.min(Integer.MAX_VALUE, cap), note);
    }

    /**
     * Les corps d'une definition, ses pistes procédurales, le poids piloté de ses couches (ADR-174 D4), le parent de
     * chaque nœud de son asset (ADR-163 D3), ses nodes de détail (ADR-192 D3, {@code null} sans), sa distance et son
     * biais de dessin (R-1785), ce que ses parts montrent selon leur étape (R-1232, {@code null} sans), le niveau de déformation
     * sous lequel elle ne descend pas (R-1250), les cibles de forme qu'elle charge (R-1261, {@code null} sans), et le conteneur
     * compilé dont ils viennent.
     */
    private record Rig(AssetRegistry.Published source, BodyRig rig, ProceduralTracks tracks, LayerWeights weights,
            int[] parents, boolean[] details, DefinitionRender render, boolean[] waterMask, TrackLinks links,
            dev.axion.render.StageMeshes stages, int deformFloor, dev.axion.render.DeformMorphs.Loaded morphs) {}

    /**
     * Rechargement des ressources du client (R-752) : maillages, textures et ressources GPU du backend
     * sont rendus, puis reconstruits à la demande ; le backend est choisi de nouveau à la passe
     * suivante (R-1490), ses shaders relus (R-760). Appelé sur le fil de rendu.
     */
    static void onResourcesReloaded() {
        closeBackend();
        nativeRefused = false;
        RIGS.clear();
        SHOWN.clear();
        DeformClient.assetsReloaded();
        if (meshes != null) {
            meshes.releaseAll();
        }
    }

    /** Le backend actif rend ce qu'il tient sur le GPU ; le suivant sera choisi au besoin. */
    private static void closeBackend() {
        if (backend != null) {
            RenderBackend closing = backend;
            backend = null;
            closing.close();
        }
    }

    /**
     * {@return le cache de maillages, créé au premier besoin, ou {@code null} sans natif}
     *
     * <p>Il vit autant que le contexte natif : son libérateur, posé sur le runtime, rend ses
     * handles avant la fermeture du contexte, sur le thread qui arrête (R-322).
     */
    private static MeshCache meshCache(AxionRuntime runtime) {
        if (meshes == null) {
            BootstrapOutcome outcome = runtime.outcome();
            if (outcome == null || !outcome.isReady()) {
                return null;
            }
            // Le client est l'exécuteur de son propre fil de rendu : les textures s'y téléversent.
            long gpuBudget = outcome.config().getInt("budgets.gpu_mem_bytes");
            MeshCache cache = new MeshCache(
                    new NativeAssetLoader(outcome.context()),
                    new VanillaTexturePipeline(),
                    LOADER,
                    Minecraft.getInstance(),
                    line -> LOGGER.warn("AXION : maillage {}", line),
                    gpuBudget);
            gpuDegradation = new GpuDegradation(gpuBudget);
            renderPrepLimit = outcome.config().getInt("budgets.render_prep_ns");
            visibleLimit = outcome.config().getInt("budgets.max_visible_instances");
            trianglesLimit = outcome.config().getInt("budgets.max_triangles_frame");
            culling = new NativeCulling(outcome.context());
            animations = new AnimationSync();
            runtime.addNativeReleaser(cache::close);
            cache.setMaterialMaps(backend != null && backend.kind() == BackendSelection.Kind.NATIVE);
            meshes = cache;
        }
        return meshes;
    }

    /**
     * Choisit le backend d'après la configuration client et l'environnement (R-1490, ADR-127 §6) :
     * le natif quand il est demandé ou laissé au choix, hors shaderpack, et qu'il démarre.
     */
    private static RenderBackend select() {
        backendStarts++;
        AxionConfig config =
                ConfigLoader.load(Scope.CLIENT, FMLPaths.CONFIGDIR.get(), System.getProperties());
        boolean shaderpackInUse = shaderpack().inUse();
        shaderpackAtSelection = shaderpackInUse;
        if (shaderpack.failure() != null && !shaderpackUnreadableLogged) {
            shaderpackUnreadableLogged = true;
            LOGGER.warn("AXION : mod de shaders présent, état de son shaderpack illisible — tenu pour en usage ({})",
                    shaderpack.failure());
        }
        String requested = config.getString("render.backend");
        maxDistance = (float) config.getFloat("render.max_distance");
        lodBias = (int) config.getInt("render.lod_bias");
        TextureAnisotropy.configure(config.getInt("render.anisotropy"));
        vanillaMaxSkinnedVertices = config.getInt("render.vanilla_max_skinned_vertices");
        configureQuality(config);
        // Le niveau est au gouverneur (`configureQuality`) ; que le serveur déforme ou non, c'est lui qui envoie ou n'envoie
        // pas de pages (`deformation.enabled` est une option commune).
        DeformClient.configure(config.getInt("render.max_deform_pages_per_frame"),
                config.getInt("render.vanilla_max_deformed_vertices"));
        lightingAtSelection = QUALITY.requestedNative();
        boolean vanillaLighting = lightingAtSelection.equals(Optional.of(false)) && !"native".equals(requested);
        NativeGlBackend candidate = shaderpackInUse || nativeRefused || vanillaLighting || "vanilla".equals(requested)
                ? null : startNative();
        BackendSelection.Selection selection =
                BackendSelection.select(requested, candidate != null, shaderpackInUse, vanillaLighting);
        RenderCapabilities capabilities = RenderCapabilities.of(selection);
        // R-1493 : une entrée unique au démarrage du backend, ce qu'il ne sait pas faire compris.
        LOGGER.info("AXION : rendu — {}", String.join("\n  ", capabilities.describe()));
        // ADR-164 : à part de la matrice du §19.2bis, que l'entrée du backend reproduit seule (R-1493).
        LOGGER.info("AXION : textures — {}", TextureAnisotropy.describe());
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime != null) {
            runtime.setRenderCapabilities(capabilities);
        }
        // ADR-127 §5 : le natif se sert des cartes de normales et ORM, le vanilla non (R-1513).
        boolean natif = selection.kind() == BackendSelection.Kind.NATIVE;
        QUALITY.backend(natif);
        // ADR-192 D7 : le profil dont la session part, et la machine qu'il décrit.
        LOGGER.info("AXION : qualité — {}\n  {}", RenderHardware.probe().describe(),
                String.join("\n  ", QualityCommands.report(QUALITY)));
        if (meshes != null) {
            meshes.setMaterialMaps(natif);
        }
        if (natif) {
            return candidate;
        }
        if (candidate != null) {
            candidate.close();
        }
        return new VanillaConsumerBackend();
    }

    /** Donne au gouverneur les options du client et ses deux budgets, préparation de rendu et triangles (ADR-192 D7, D9). */
    private static void configureQuality(AxionConfig config) {
        String backendChoice = config.getString("render.backend");
        // ADR-192 D10 : un backend nommé est le choix d'éclairage du joueur ; aucun mod ne passe devant.
        QUALITY.pinLighting("auto".equals(backendChoice)
                ? Optional.empty()
                : Optional.of("render.backend = " + backendChoice));
        AxionRuntime runtime = RuntimeAccess.get();
        BootstrapOutcome outcome = runtime == null ? null : runtime.outcome();
        long budget = outcome == null || !outcome.isReady() ? 0 : outcome.config().getInt("budgets.render_prep_ns");
        int ceiling = (int) Math.min(Integer.MAX_VALUE, config.getInt("render.max_skinned_instances"));
        // `deformation.quality`, option commune, propose le niveau de l'installation ; `quality.deformation`, au joueur, prime.
        String installation = outcome == null || !outcome.isReady()
                ? "auto"
                : outcome.config().getString("deformation.quality");
        for (String refused : QUALITY.configure(QualityOptions.forced(config::getString, installation), ceiling, budget)) {
            LOGGER.warn("AXION : {}", refused);
        }
        QUALITY.triangleBudget(outcome == null || !outcome.isReady()
                ? 0
                : outcome.config().getInt("budgets.max_triangles_frame"));
    }

    /**
     * {@return le backend natif démarré, ou {@code null} s'il ne peut pas l'être : contexte sans
     * OpenGL 3.3, ou shaders refusés — {@code E-4001}, journalisé avec le log du pilote, jamais un
     * crash (R-761)}
     */
    private static NativeGlBackend startNative() {
        String missing = NativeGlBackend.missingCapability();
        if (missing != null) {
            LOGGER.warn("AXION : backend natif indisponible — {}", missing);
            return null;
        }
        AxionConfig config = ConfigLoader.load(Scope.CLIENT, FMLPaths.CONFIGDIR.get(), System.getProperties());
        int variants = (int) Math.min(Integer.MAX_VALUE, config.getInt("render.max_shader_variants"));
        // R-760 : le cache binaire des programmes, sous <gameDir>/axion/cache/shaders/.
        Path cache = FMLPaths.GAMEDIR.get().resolve("axion").resolve("cache").resolve("shaders");
        try {
            NativeGlBackend created = NativeGlBackend.create(Minecraft.getInstance().getResourceManager(), cache, variants);
            created.setInstancingThreshold((int) Math.min(Integer.MAX_VALUE, config.getInt("render.instancing_threshold")));
            created.setIndirect(config.getBoolean("render.indirect"));
            return created;
        } catch (NativeShaders.ShaderFailure failure) {
            LOGGER.error("AXION : shaders du backend natif refusés, bascule sur vanilla (E-4001) — {}",
                    failure.getMessage());
            return null;
        }
    }
}
