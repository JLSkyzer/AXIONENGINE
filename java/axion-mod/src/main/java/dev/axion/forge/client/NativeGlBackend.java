package dev.axion.forge.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import dev.axion.asset.GeometryTransfer;
import dev.axion.asset.MaterialTransfer;
import dev.axion.render.BackendSelection;
import dev.axion.render.DepthOrder;
import dev.axion.render.GpuPassTimings;
import dev.axion.render.InstanceLayout;
import dev.axion.render.InstanceRuns;
import dev.axion.render.MeshLook;
import dev.axion.render.NodeLooks;
import dev.axion.render.RenderAsset;
import dev.axion.render.MorphAsset;
import dev.axion.render.RenderPrepCodec;
import dev.axion.render.DeformAsset;
import dev.axion.render.DeformRegionTable;
import dev.axion.render.ShaderVariant;
import dev.axion.render.ShaderVariants;
import dev.axion.render.SkinStream;
import dev.axion.render.SurfacePass;
import dev.axion.render.TextureBinding;
import dev.axion.render.TextureRegion;
import dev.axion.render.WorldLight;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Objects;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL43;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Backend NATIVE_GL (C-60, ADR-127) : les assemblies par les tampons et les shaders d'AXION.
 *
 * <p>Chaque mesh posé d'une assembly prête est un {@code glDrawElementsInstancedBaseVertex} depuis son
 * arène (C-62), sous la transformation que porte son bloc d'instance : sa pose de repos (ADR-119),
 * puis l'orientation et la position interpolées du corps, relatives à la caméra et composées en
 * {@code double} (ADR-127 §2). Même géométrie, même pose, mêmes meshes visibles que le backend vanilla
 * (R-1492) ; seul l'éclairage diffère, comme le déclare la matrice de R-1493 : la BRDF du §19.5 sous
 * le soleil ou la lune, une ambiante ciel–sol, la lightmap de Minecraft et son brouillard
 * ({@link WorldLight}).
 *
 * <p>Passes du §19.10 : OPAQUE, CUTOUT (variante {@code CUTOUT} de R-762), puis EMISSIVE, additive,
 * au stage {@code AFTER_ENTITIES} ; TRANSLUCENT au stage {@code AFTER_TRANSLUCENT_BLOCKS}, du plus loin
 * au plus près dans l'ordre du backend vanilla ({@link DepthOrder}), profondeur non écrite.
 *
 * <p>État GL (§19.3) : ce que Minecraft garde en cache — mélange, profondeur, faces, textures liées,
 * programme — ne change que par {@code RenderSystem} et {@code GlStateManager} (R-1500) ; VAO,
 * tampons, attributs et sens des faces avant sont touchés directement (R-1501). Chaque passe finit
 * sur l'état que laissent les {@code RenderType} en se refermant — mélange coupé, test de profondeur
 * coupé, faces arrière cachées —, ses textures déliées comme le fait {@code ShaderInstance.clear},
 * aucun VAO ni programme lié, et le traqueur de {@code BufferUploader} invalidé ; le garde de la passe
 * centrale rend ensuite les liaisons qu'il a trouvées (R-1502).
 *
 * <p>Quand {@code skinning} est forcé à Q-0 (ADR-192 D3), une assembly arrive avec sa palette pour le CPU : ses
 * meshes skinnés sont portés par leurs os dans un flux de sommets de la passe, puis dessinés un à un par le
 * programme sans skinning.
 *
 * <p>Tant que rien n'est prêt, l'assembly reçoit la boîte de repli du backend vanilla, à l'identique.
 *
 * <p>Render thread seul (R-1504, INV-12).
 */
final class NativeGlBackend implements RenderBackend {

    private static final Logger LOGGER = LoggerFactory.getLogger("axion");

    /** La variante des surfaces découpées (R-762). */
    private static final ShaderVariant CUTOUT = ShaderVariant.of(ShaderVariant.Define.CUTOUT);

    /** La transformation de repos d'un mesh skinné : l'identité, sa palette le porte dans l'espace de l'asset. */
    private static final float[] SKINNED_REST = {1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f};

    /** Un mesh posé qui ne se dessine pas depuis le flux des sommets skinnés au CPU. */
    private static final int NOT_STREAMED = -1;

    /** Teinte d'une instance : aucune, en M3. */
    private static final float[] NO_TINT = {1.0f, 1.0f, 1.0f, 1.0f};

    private final NativeShaders shaders;
    private final NativeMeshes meshes;

    /** Les palettes d'os des meshes skinnés (C-66), que le culling natif remet à chaque frame. */
    private final NativePalettes palettes = new NativePalettes();

    /**
     * Le champ de déformation sur le GPU (C-68), ou {@code null} : le contexte n'offre pas ce qu'il lui faut. Les meshes
     * qu'il déformerait se dessinent alors tels que l'asset les a posés, et le journal le dit une fois.
     */
    private final NativeDeform deformGpu;

    /** Les cibles de forme des assets dessinés (R-1261, ADR-247). */
    private final NativeMorphs morphs = new NativeMorphs();

    /** Les enregistrements de région des assemblies de la passe en cours, rangés en pages d'UBO. */
    private DeformRegionTable.Layout deformLayout = new DeformRegionTable.Layout();

    /** Les sommets que la passe en cours skinne au CPU (ADR-192 D3). */
    private final SkinStream skinStream = new SkinStream();

    /** Les boîtes de repli : celles du backend vanilla. */
    private final VanillaConsumerBackend boxes = new VanillaConsumerBackend();

    /** Le temps GPU de ses passes (§31.1, ADR-146 §2), par horodatages GPU. */
    private final GpuPassTimings timings = new GpuPassTimings(new GlTimestamps());

    /** Blocs d'instance d'une passe, avant téléversement ; agrandi par doublement. */
    private ByteBuffer instances = ByteBuffer.allocateDirect(InstanceLayout.BYTES * 64).order(ByteOrder.LITTLE_ENDIAN);

    /** Le VAO lié pendant une passe, pour ne le relier qu'au changement d'arène. */
    private int boundVao;

    /** La texture liée à chaque unité pendant une passe ; {@code null} : aucune encore. */
    private final TextureBinding[] boundTextures = new TextureBinding[NativeShaders.TORN_ORM_UNIT + 1];

    /** Le sens des faces avant pendant une passe. */
    private int frontFace = GL11.GL_CCW;

    /**
     * Ordre des opaques (C-64, étape 5) : par arène de l'asset, mesh et sens des faces — la clé de
     * regroupement de C-65 —, pour que les dessins de même clé se suivent et s'instancient.
     */
    private static final Comparator<Part> OPAQUE_ORDER = Comparator.comparingInt((Part part) -> part.gpu().vao())
            .thenComparingInt(Part::rank)
            .thenComparing(part -> InstanceLayout.mirrors(part.rows()))
            .thenComparing(Part::skinned)
            .thenComparing(Part::streams)
            .thenComparingInt(Part::deformOrder)
            .thenComparing(part -> part.morph() != null);

    /** {@code render.instancing_threshold} : taille minimale d'une série dessinée d'un seul appel. */
    private int instancingThreshold = 4;

    /** Appels de dessin de la frame en cours, passes opaques et translucide (T-477, T-485). */
    private int drawCalls;

    /** Appels de dessin de la dernière frame achevée. */
    private int lastDrawCalls;

    /**
     * Le chemin indirect (C-65, R-782) : sous GL 4.3 et {@code render.indirect}, les séries instanciées
     * consécutives qui partagent tout leur état se dessinent d'un seul {@code glMultiDrawElementsIndirect}.
     */
    private boolean indirect;

    /** Tampon des commandes indirectes, créé au premier usage ; 0 tant qu'il n'y en a pas. */
    private int indirectBuffer;

    /** Taille d'une {@code DrawElementsIndirectCommand}, en octets. */
    private static final int INDIRECT_COMMAND_BYTES = 20;

    /** Commandes d'un appel indirect : cinq {@code uint} chacune (count, instances, index, base, instance). */
    private ByteBuffer commands = ByteBuffer.allocateDirect(INDIRECT_COMMAND_BYTES * 64).order(ByteOrder.LITTLE_ENDIAN);

    private NativeGlBackend(NativeShaders shaders, NativeMeshes meshes) {
        this.shaders = shaders;
        this.meshes = meshes;
        String missing = NativeDeform.missingCapability();
        if (missing == null) {
            this.deformGpu = new NativeDeform();
            DeformClient.attach(deformGpu);
        } else {
            this.deformGpu = null;
            LOGGER.warn("AXION : déformation au GPU indisponible — {} ; les meshes déformables se dessinent au repos", missing);
        }
    }

    /**
     * {@return ce qui manque au contexte pour le backend natif, ou {@code null} : rien} Le backend
     * demande OpenGL 3.3 (§19.2).
     */
    static String missingCapability() {
        RenderSystem.assertOnRenderThread();
        if (GL.getCapabilities().OpenGL33) {
            return null;
        }
        return "OpenGL 3.3 absent du contexte (" + GL11.glGetString(GL11.GL_VERSION) + ")";
    }

    /**
     * Démarre le backend : ses programmes sont compilés, ses ressources GPU viendront au premier
     * dessin de chaque asset.
     *
     * @param resources ressources du client, où sont ses shaders (R-760)
     * @param shaderCache {@code <gameDir>/axion/cache/shaders/}, le cache binaire des programmes (R-760)
     * @param maxVariants {@code render.max_shader_variants} (R-762)
     * @return le backend
     * @throws NativeShaders.ShaderFailure si un programme ne se compile ou ne se lie pas ({@code E-4001})
     */
    static NativeGlBackend create(ResourceManager resources, Path shaderCache, int maxVariants)
            throws NativeShaders.ShaderFailure {
        RenderSystem.assertOnRenderThread();
        NativeShaders shaders = NativeShaders.compile(resources, shaderCache, maxVariants);
        try {
            return new NativeGlBackend(shaders, new NativeMeshes());
        } catch (RuntimeException failure) {
            shaders.close();
            throw failure;
        }
    }

    @Override
    public BackendSelection.Kind kind() {
        return BackendSelection.Kind.NATIVE;
    }

    @Override
    public long gpuBytes() {
        // R-750 : toute allocation GPU est comptée, les tampons du champ de déformation et des cibles de forme compris.
        return meshes.gpuBytes() + deformBytes() + morphBytes();
    }

    @Override
    public void evict(RenderAsset asset) {
        RenderSystem.assertOnRenderThread();
        meshes.evict(asset);
        morphs.evict(asset);
    }

    @Override
    public void renderOpaque(Frame frame) {
        timings.begin(GpuPassTimings.Pass.OPAQUE);
        try {
            drawOpaque(frame);
        } finally {
            timings.end(GpuPassTimings.Pass.OPAQUE);
        }
    }

    @Override
    public void renderTranslucent(Frame frame) {
        timings.begin(GpuPassTimings.Pass.TRANSLUCENT);
        try {
            drawTranslucent(frame);
        } finally {
            timings.end(GpuPassTimings.Pass.TRANSLUCENT);
        }
    }

    /** {@return les octets GPU des tampons du champ de déformation, 0 sans lui} */
    long deformBytes() {
        return deformGpu == null ? 0 : deformGpu.gpuBytes();
    }

    /** {@return les octets GPU des cibles de forme} */
    long morphBytes() {
        return morphs.gpuBytes();
    }

    /** {@return le temps GPU de ses passes, tel qu'il est connu à cette frame} */
    GpuPassTimings gpuTimings() {
        return timings;
    }

    /** Passes 1, 2 et 5 du §19.10, et les boîtes de repli des assemblies pas encore prêtes. */
    private void drawOpaque(Frame frame) {
        meshes.nextFrame();
        morphs.nextFrame();
        shaders.poll();
        lastDrawCalls = drawCalls;
        drawCalls = 0;
        List<Part> parts = gather(frame, false);
        parts.sort(OPAQUE_ORDER);
        if (!parts.isEmpty()) {
            Environment environment = Environment.of(frame);
            int activeTexture = GlStateManager._getActiveTexture();
            try {
                begin(parts, environment);

                RenderSystem.disableBlend();
                RenderSystem.enableDepthTest();
                RenderSystem.depthFunc(GL11.GL_LEQUAL);
                RenderSystem.depthMask(true);
                drawSurfaces(parts, SurfacePass.OPAQUE, ShaderVariant.BASE, environment);
                drawSurfaces(parts, SurfacePass.CUTOUT, CUTOUT, environment);

                // Passe 5 : l'émission s'ajoute à la surface, sans écrire la profondeur. ADR-163 D3 : une assembly
                // dont les pistes pilotent l'apparence y porte sa teinte multipliée par son émission.
                RenderSystem.enableBlend();
                RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE);
                RenderSystem.depthMask(false);
                if (parts.stream().anyMatch(part -> part.looks() != null)) {
                    uploadInstances(parts, true);
                }
                drawEmission(parts, environment);
            } finally {
                finish(activeTexture);
            }
        }
        List<Assembly> pending = new ArrayList<>();
        for (Assembly assembly : frame.assemblies()) {
            if (assembly.asset() == null) {
                pending.add(assembly);
            }
        }
        if (!pending.isEmpty()) {
            boxes.renderOpaque(new Frame(frame.pose(), frame.camera(), frame.partialTick(), frame.buffers(), pending));
        }
    }

    /**
     * Règle le seuil d'instancing, {@code render.instancing_threshold} : une série de dessins de même clé
     * plus courte se dessine dessin par dessin (R-781).
     *
     * @param threshold taille minimale d'une série instanciée ; 0 ou 1, toute série l'est
     */
    void setInstancingThreshold(int threshold) {
        instancingThreshold = Math.max(0, threshold);
    }

    /**
     * Demande le chemin indirect ({@code render.indirect}) : il n'est pris que si le contexte offre GL 4.3.
     *
     * @param wanted vrai pour le prendre quand il est disponible
     */
    void setIndirect(boolean wanted) {
        RenderSystem.assertOnRenderThread();
        indirect = wanted && GL.getCapabilities().OpenGL43;
    }

    /** {@return vrai si le chemin indirect est pris} */
    boolean indirect() {
        return indirect;
    }

    /** {@return vrai si le contexte offre le chemin indirect (GL 4.3)} */
    static boolean indirectAvailable() {
        RenderSystem.assertOnRenderThread();
        return GL.getCapabilities().OpenGL43;
    }

    /** {@return ce que le contexte dit du chemin indirect : sa version, GL 4.3 et les extensions qui le portent} */
    static String indirectSupport() {
        RenderSystem.assertOnRenderThread();
        var caps = GL.getCapabilities();
        return "GL " + GL11.glGetString(GL11.GL_VERSION) + " ; OpenGL43 " + caps.OpenGL43
                + ", ARB_multi_draw_indirect " + caps.GL_ARB_multi_draw_indirect
                + ", ARB_draw_indirect " + caps.GL_ARB_draw_indirect
                + ", ARB_base_instance " + caps.GL_ARB_base_instance;
    }

    /** {@return la table des palettes d'os, que le culling natif remplit à chaque frame (C-66)} */
    NativePalettes palettes() {
        return palettes;
    }

    /** {@return le seuil d'instancing en vigueur} */
    int instancingThreshold() {
        return instancingThreshold;
    }

    /** {@return les appels de dessin de la dernière frame achevée} */
    int lastDrawCalls() {
        return lastDrawCalls;
    }

    /**
     * {@return vrai si deux meshes posés ont la même clé de regroupement : même asset, mesh, sens des faces}
     * Un mesh skinné ne s'instancie qu'avec un skinné, et jamais sous le repli UBO : chaque dessin y lie la
     * page de sa palette (C-66). Un mesh skinné au CPU a ses sommets à lui : il ne s'instancie pas.
     */
    private boolean sameKey(Part a, Part b) {
        return !a.streams()
                && !b.streams()
                && a.gpu() == b.gpu()
                && a.rank() == b.rank()
                && InstanceLayout.mirrors(a.rows()) == InstanceLayout.mirrors(b.rows())
                && a.skinned() == b.skinned()
                && !(a.skinned() && palettes.ubo())
                && sameDeformation(a, b)
                && sameMorph(a, b)
                && java.util.Arrays.equals(a.scroll(), b.scroll());
    }

    /**
     * {@return vrai si deux meshes posés partagent tout l'état d'un dessin} — arène, passe, matériau,
     * textures, plage d'UV, faces : un seul appel indirect peut alors les dessiner (R-782).
     */
    private static boolean sameState(Part a, Part b) {
        return !a.streams()
                && !b.streams()
                && a.gpu() == b.gpu()
                && a.look().pass() == b.look().pass()
                && a.look().material() == b.look().material()
                && a.look().doubleSided() == b.look().doubleSided()
                && a.look().fullbright() == b.look().fullbright()
                && Objects.equals(a.asset().albedo(a.rank()), b.asset().albedo(b.rank()))
                && Objects.equals(a.asset().normalMap(a.rank()), b.asset().normalMap(b.rank()))
                && Objects.equals(a.asset().orm(a.rank()), b.asset().orm(b.rank()))
                && a.mesh().uvMin() == b.mesh().uvMin()
                && a.mesh().uvSpan() == b.mesh().uvSpan()
                && InstanceLayout.mirrors(a.rows()) == InstanceLayout.mirrors(b.rows())
                && a.skinned() == b.skinned()
                // Chaque mesh déformé a ses uniformes — sa matrice de part, le décalage de ses sommets — : il se dessine seul.
                && a.deform() == null
                && b.deform() == null
                && a.morph() == null
                && b.morph() == null
                && java.util.Arrays.equals(a.scroll(), b.scroll());
    }

    /**
     * {@return vrai si deux meshes posés se dessinent sous la même déformation (R-1523)} Même variante, même page de la
     * table des régions — le décalage de chaque instance est dans son bloc —, même matrice de part, mêmes normales.
     */
    private static boolean sameDeformation(Part a, Part b) {
        if (a.deform() == null || b.deform() == null) {
            return a.deform() == b.deform();
        }
        return a.deform().kind() == b.deform().kind()
                && a.deform().page() == b.deform().page()
                && a.deform().draw().keepNormals() == b.deform().draw().keepNormals()
                && a.deform().bias() == b.deform().bias()
                && java.util.Arrays.equals(a.deform().draw().toPart(), b.deform().draw().toPart());
    }

    /** {@return vrai si deux meshes posés montrent les mêmes cibles de forme aux mêmes poids, ou n'en montrent aucune} */
    private static boolean sameMorph(Part a, Part b) {
        if (a.morph() == null || b.morph() == null) {
            return a.morph() == b.morph();
        }
        return a.morph().gpu() == b.morph().gpu()
                && a.morph().bias() == b.morph().bias()
                && Arrays.equals(a.morph().shape().weights(), b.morph().shape().weights());
    }

    /** {@return les séries de dessins de même clé, dans l'ordre des meshes posés} */
    private List<InstanceRuns.Run> runs(List<Part> parts) {
        return InstanceRuns.of(parts.size(), (a, b) -> sameKey(parts.get(a), parts.get(b)), instancingThreshold);
    }

    /** Passe 4 du §19.10 : les translucides, du plus loin au plus près. */
    private void drawTranslucent(Frame frame) {
        List<Part> parts = gather(frame, true);
        if (parts.isEmpty()) {
            return;
        }
        double[] distances = new double[parts.size()];
        for (int rank = 0; rank < distances.length; rank++) {
            distances[rank] = squaredDistance(parts.get(rank));
        }
        List<Part> sorted = new ArrayList<>(parts.size());
        for (int rank : DepthOrder.farToNear(distances)) {
            sorted.add(parts.get(rank));
        }
        Environment environment = Environment.of(frame);
        int activeTexture = GlStateManager._getActiveTexture();
        try {
            begin(sorted, environment);
            RenderSystem.enableBlend();
            RenderSystem.blendFuncSeparate(
                    GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                    GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            RenderSystem.depthMask(false);
            drawSurfaces(sorted, SurfacePass.TRANSLUCENT, ShaderVariant.BASE, environment);
        } finally {
            finish(activeTexture);
        }
    }

    /** {@return l'échec d'une variante compilée à la demande, ou {@code null} : aucun (R-761)} */
    @Override
    public String failure() {
        NativeShaders.ShaderFailure failure = shaders.failure();
        return failure == null ? null : failure.getMessage();
    }

    /** {@return ce que le banc de rendu relève des programmes (T-512, T-905)} */
    NativeShaders.Stats shaderStats() {
        return shaders.stats();
    }

    /** {@return où en est la variante des surfaces découpées ; {@code null} : jamais demandée} */
    ShaderVariants.State cutoutState() {
        return shaders.state(CUTOUT);
    }

    /**
     * Oublie la variante des surfaces découpées, pour que le banc de rendu mesure sa remise en service
     * (T-904).
     *
     * @param fromCache vrai pour qu'elle soit relue du cache binaire, faux pour qu'elle se compile
     * @return vrai si elle était prête
     */
    boolean forgetCutout(boolean fromCache) {
        return shaders.forget(CUTOUT, fromCache);
    }

    /** {@return le temps, en nanosecondes, que les variantes à la demande ont pris au render thread à la dernière frame} */
    long lastShaderPollNanos() {
        return shaders.lastPollNanos();
    }

    /** Rend tous ses objets GL ; un objet resté vivant est une fuite, journalisée (R-744). */
    @Override
    public void close() {
        RenderSystem.assertOnRenderThread();
        meshes.close();
        shaders.close();
        timings.close();
        palettes.close();
        morphs.close();
        if (deformGpu != null) {
            DeformClient.attach(null);
            deformGpu.close();
        }
        if (indirectBuffer != 0) {
            GL15.glDeleteBuffers(indirectBuffer);
            NativeGlObjects.deleted();
            indirectBuffer = 0;
        }
        int left = NativeGlObjects.closed();
        if (left != 0) {
            LOGGER.error("AXION : le backend natif laisse {} objet(s) GL en vie à sa fermeture (R-744)", left);
        }
    }

    /**
     * {@return les meshes posés d'une passe : pour la passe 4, les translucides ; sinon tous ceux que
     * dessinent les passes 1, 2 et 5} Chaque asset est préparé — téléversé à son premier dessin — avant
     * qu'aucun VAO ne soit lié pour dessiner.
     */
    private List<Part> gather(Frame frame, boolean translucent) {
        skinStream.reset();
        deformLayout = new DeformRegionTable.Layout();
        List<Part> parts = new ArrayList<>();
        Vec3 camera = frame.camera();
        for (Assembly assembly : frame.assemblies()) {
            RenderAsset asset = assembly.asset();
            if (asset == null || asset.mesh().vertexCount() == 0) {
                continue;
            }
            BodyParts bodies = null;
            AssemblyPlacement root = null;
            NativeMeshes.GpuAsset gpu = null;
            // C-68 : le champ de l'assembly, ses enregistrements rangés une fois pour tous ses dessins.
            DeformClient.Prepared deformed = deformGpu == null ? null : DeformClient.preparedFor(assembly.entity());
            DeformRegionTable.Placement placed = deformed == null ? null : deformLayout.place(deformed.block().bytes());
            for (int rank = 0; rank < assembly.draws().size(); rank++) {
                GeometryTransfer.Draw draw = assembly.draws().get(rank);
                MeshLook look = asset.look(draw.mesh());
                boolean surface = look.pass() == SurfacePass.TRANSLUCENT;
                boolean wanted = translucent ? surface : !surface || asset.emits(draw.mesh());
                GeometryTransfer.Mesh mesh = asset.mesh().meshes().get(draw.mesh());
                // ADR-163 D3 : un dessin que ses pistes cachent n'est émis dans aucune passe.
                if (!wanted || !look.visible() || mesh.indexCount() == 0 || NodeLooks.hidden(assembly.looks(), rank)) {
                    continue;
                }
                if (bodies == null) {
                    root = AssemblyPlacement.of(frame.partialTick(), assembly.entity());
                    bodies = BodyParts.of(root, assembly.rig());
                    gpu = meshes.prepare(asset);
                }
                // C-66 : un mesh skinné, que sa palette porte dans l'espace de l'asset, se pose à la racine sans
                // sa matrice de dessin, que glTF ignore. ADR-151 D9 : les autres, à la pose du corps qui porte
                // leur node. Sans palette, un mesh skinné se dessine au repos, comme les autres.
                boolean skinned = mesh.has(GeometryTransfer.MESH_SKINNED)
                        && assembly.palette() != RenderPrepCodec.NO_PALETTE;
                // ADR-192 D3 : au CPU (Q-0), les sommets portés par les os vont au flux de la passe.
                boolean streams = mesh.has(GeometryTransfer.MESH_SKINNED) && assembly.skin() != null;
                boolean carried = skinned || streams;
                DeformAsset.Draw field = deformed == null ? null
                        : deformed.asset().draw(draw.mesh(), draw.node(), draw.nodeFlags(), carried);
                DeformAsset.Kind kind = deformed == null ? DeformAsset.Kind.NONE
                        : DeformAsset.kind(field, deformed.block(), asset.torn(draw.mesh()) != null);
                // ADR-234 D11 : une pièce abîmée se dessine découpée à la maille du champ, sur les mêmes sommets ; son rang,
                // qui dit son matériau, reste celui de l'auteur.
                int shown = kind == DeformAsset.Kind.NONE ? draw.mesh() : deformed.asset().drawn(draw.mesh());
                int streamed = streams ? skinStream.add(assembly.skin(), asset.mesh(), shown) : NOT_STREAMED;
                AssemblyPlacement at = carried ? root : bodies.at(draw);
                Quaternionf q = at.rotation();
                float[] rows = InstanceLayout.modelRows(
                        at.x() - camera.x, at.y() - camera.y, at.z() - camera.z,
                        q.x(), q.y(), q.z(), q.w(), carried ? SKINNED_REST : bodies.model(draw));
                // R-1242, T-910 : sans champ montré, le dessin prend la variante sans déformation. gl_VertexID est le rang du
                // sommet plus la base du dessin ; le résidu s'adresse au rang dans l'asset.
                DeformPart deform = kind == DeformAsset.Kind.NONE ? null
                        : new DeformPart(kind, field, placed.page(), placed.offset(),
                                mesh.vertexOffset() - (streams ? streamed : gpu.baseVertex(mesh)));
                // R-1261 : au CPU (Q-0), les cibles ont déjà bougé les sommets du flux ; sans poids, la variante d'avant.
                MorphAsset.Shape shape = deformed == null || streams ? null : deformed.shape();
                NativeMorphs.Held morphed = shape == null || !shape.touches(draw.mesh()) ? null : morphs.prepare(shape.asset(), asset);
                MorphPart morph = morphed == null ? null
                        : new MorphPart(morphed, shape, mesh.vertexOffset() - gpu.baseVertex(mesh) - shape.asset().first());
                parts.add(new Part(asset, gpu, asset.mesh().meshes().get(shown), draw.mesh(), look, rows, at.light(),
                        skinned ? assembly.palette() : RenderPrepCodec.NO_PALETTE, assembly.looks(), rank, streamed,
                        deform, morph));
            }
        }
        return parts;
    }

    /** {@return la distance au carré, de la caméra au centre d'un mesh posé (R-1580)} */
    private static double squaredDistance(Part part) {
        float[] r = part.rows();
        float[] c = part.look().center();
        double x = r[0] * c[0] + r[1] * c[1] + r[2] * c[2] + r[3];
        double y = r[4] * c[0] + r[5] * c[1] + r[6] * c[2] + r[7];
        double z = r[8] * c[0] + r[9] * c[1] + r[10] * c[2] + r[11];
        return x * x + y * y + z * z;
    }

    /**
     * Téléverse le bloc de chaque instance (ADR-163 D3) : sa teinte est la couleur de son dessin, multipliée par son
     * émission pour la passe d'émission ; blanche sans apparence.
     */
    private void uploadInstances(List<Part> parts, boolean emission) {
        int bytes = parts.size() * InstanceLayout.BYTES;
        if (instances.capacity() < bytes) {
            instances = ByteBuffer.allocateDirect(Math.max(bytes, instances.capacity() * 2)).order(ByteOrder.LITTLE_ENDIAN);
        }
        instances.clear();
        for (Part part : parts) {
            InstanceLayout.write(instances, part.rows(),
                    part.looks() == null ? NO_TINT : NodeLooks.tint(part.looks(), part.draw(), emission), part.light(),
                    part.skinned() ? palettes.offset(part.palette()) : 0,
                    part.deform() == null ? 0 : part.deform().offset(), 0);
        }
        instances.flip();
        meshes.uploadInstances(instances);
    }

    /** Ouvre une passe : blocs d'instance et sommets skinnés au CPU téléversés, lightmap liée, unité de l'albedo active. */
    private void begin(List<Part> parts, Environment environment) {
        uploadInstances(parts, false);
        if (!skinStream.isEmpty()) {
            meshes.uploadSkinned(skinStream.data());
        }

        RenderSystem.activeTexture(GL13.GL_TEXTURE0 + NativeShaders.LIGHTMAP_UNIT);
        RenderSystem.bindTexture(environment.lightmap());
        if (deformGpu != null && deformLayout.pages() > 0) {
            deformGpu.uploadTable(deformLayout.bytes(), deformLayout.signature());
            deformGpu.bindForPass();
        }
        RenderSystem.activeTexture(GL13.GL_TEXTURE0 + NativeShaders.ALBEDO_UNIT);
        boundVao = 0;
        Arrays.fill(boundTextures, null);
        frontFace = GL11.GL_CCW;
    }

    /**
     * Les surfaces d'une passe, 1, 2 ou 4, par un programme de surface. La variante n'est demandée
     * qu'avec la première surface de la passe : une variante que rien ne dessine ne se compile pas
     * (R-762) ; tant qu'elle n'est pas prête, la base dessine à sa place.
     */
    private void drawSurfaces(List<Part> parts, SurfacePass pass, ShaderVariant variant, Environment environment) {
        NativeShaders.Program program = null;
        ShaderVariant current = null;
        List<InstanceRuns.Run> runs = runs(parts);
        for (int index = 0; index < runs.size(); index++) {
            InstanceRuns.Run run = runs.get(index);
            Part part = parts.get(run.start());
            if (part.look().pass() != pass) {
                continue;
            }
            ShaderVariant wanted = part.variant(variant);
            if (program == null || !wanted.equals(current)) {
                // C-66 : un mesh skinné prend la variante SKINNED de la passe, les autres la sienne ; C-68 : un mesh
                // qui touche un champ montré, la déformation de plus. L'ordre de la passe reste celui des meshes posés.
                program = shaders.surface(wanted);
                GlStateManager._glUseProgram(program.id);
                environment.upload(program, true);
                if (part.skinned()) {
                    usePalettes(program);
                }
                current = wanted;
            }
            MaterialTransfer.Material material = part.look().material();
            TextureRegion region = part.asset().albedo(part.rank());
            meshUniforms(program, part, region);
            morphUniforms(program, part);
            deformUniforms(program, part);
            float[] albedo = material.albedoFactor();
            GL20.glUniform4f(program.uniform("u_albedo_factor"), albedo[0], albedo[1], albedo[2], albedo[3]);
            GL20.glUniform1f(program.uniform("u_metallic"), material.metallic());
            GL20.glUniform1f(program.uniform("u_roughness"), material.roughness());
            GL20.glUniform1f(program.uniform("u_alpha_cutoff"), material.alphaCutoff());
            GL20.glUniform1i(program.uniform("u_vertex_color"),
                    (material.flags() & MaterialTransfer.FLAG_VERTEX_COLOR) != 0 ? 1 : 0);
            GL20.glUniform1i(program.uniform("u_fullbright"), part.look().fullbright() ? 1 : 0);
            // ADR-127 §5 : cartes de normales et ORM, chacune sur son unité, sous sa tuile.
            TextureRegion normal = part.asset().normalMap(part.rank());
            GL20.glUniform1i(program.uniform("u_normal_mapped"), normal == null ? 0 : 1);
            if (normal != null) {
                bindTexture(NativeShaders.NORMAL_UNIT, normal.binding());
                regionUniform(program, "u_normal_region", normal);
                GL20.glUniform1f(program.uniform("u_normal_scale"), material.normalScale());
            }
            TextureRegion orm = part.asset().orm(part.rank());
            GL20.glUniform1i(program.uniform("u_orm_mapped"), orm == null ? 0 : 1);
            if (orm != null) {
                bindTexture(NativeShaders.ORM_UNIT, orm.binding());
                regionUniform(program, "u_orm_region", orm);
                GL20.glUniform1f(program.uniform("u_occlusion_strength"), material.occlusionStrength());
            }
            if (part.deform() != null && part.deform().kind() == DeformAsset.Kind.DEFORMED_TORN) {
                tornUniforms(program, part);
            }
            if (indirect && run.instanced() && !part.streams()) {
                // R-782 : les séries instanciées suivantes au même état partent du même appel.
                int last = index;
                while (last + 1 < runs.size()
                        && runs.get(last + 1).instanced()
                        && sameState(part, parts.get(runs.get(last + 1).start()))) {
                    last++;
                }
                drawIndirect(parts, runs.subList(index, last + 1), region);
                index = last;
            } else {
                drawRun(part, run, region);
            }
        }
    }

    /**
     * Le matériau du bord déchiré d'un mesh (R-1281, ADR-246) : ses facteurs, ses trois textures, chacune sur son unité et
     * sous sa tuile. La variante {@code DEFORMED_TORN} n'est choisie que pour un mesh dont le modèle déclare ce matériau.
     */
    private void tornUniforms(NativeShaders.Program program, Part part) {
        RenderAsset.TornLook torn = part.asset().torn(part.rank());
        MaterialTransfer.Material material = torn.material();
        TextureRegion albedo = torn.albedo();
        bindTexture(NativeShaders.TORN_ALBEDO_UNIT, albedo == null ? VanillaConsumerBackend.NEUTRAL : albedo.binding());
        if (albedo == null) {
            GL20.glUniform4f(program.uniform("u_torn_uv_region"), 0.0f, 0.0f, 1.0f, 1.0f);
        } else {
            regionUniform(program, "u_torn_uv_region", albedo);
        }
        float[] factor = material.albedoFactor();
        GL20.glUniform4f(program.uniform("u_torn_albedo_factor"), factor[0], factor[1], factor[2], factor[3]);
        GL20.glUniform1f(program.uniform("u_torn_metallic"), material.metallic());
        GL20.glUniform1f(program.uniform("u_torn_roughness"), material.roughness());
        GL20.glUniform1f(program.uniform("u_torn_alpha_cutoff"), material.alphaCutoff());
        TextureRegion normal = torn.normal();
        GL20.glUniform1i(program.uniform("u_torn_normal_mapped"), normal == null ? 0 : 1);
        if (normal != null) {
            bindTexture(NativeShaders.TORN_NORMAL_UNIT, normal.binding());
            regionUniform(program, "u_torn_normal_region", normal);
            GL20.glUniform1f(program.uniform("u_torn_normal_scale"), material.normalScale());
        }
        TextureRegion orm = torn.orm();
        GL20.glUniform1i(program.uniform("u_torn_orm_mapped"), orm == null ? 0 : 1);
        if (orm != null) {
            bindTexture(NativeShaders.TORN_ORM_UNIT, orm.binding());
            regionUniform(program, "u_torn_orm_region", orm);
            GL20.glUniform1f(program.uniform("u_torn_occlusion_strength"), material.occlusionStrength());
        }
    }

    /**
     * Dessine des séries instanciées au même état d'un seul {@code glMultiDrawElementsIndirect} : une
     * commande par série, dont {@code baseInstance} désigne le premier de ses blocs d'instance.
     */
    private void drawIndirect(List<Part> parts, List<InstanceRuns.Run> runs, TextureRegion region) {
        Part first = parts.get(runs.get(0).start());
        bindForDraw(first, region);
        meshes.pointInstance(0);
        int bytes = runs.size() * INDIRECT_COMMAND_BYTES;
        if (commands.capacity() < bytes) {
            commands = ByteBuffer.allocateDirect(Math.max(bytes, commands.capacity() * 2)).order(ByteOrder.LITTLE_ENDIAN);
        }
        commands.clear();
        for (InstanceRuns.Run run : runs) {
            Part part = parts.get(run.start());
            commands.putInt(part.mesh().indexCount())
                    .putInt(run.count())
                    .putInt((int) (part.gpu().indexByteOffset(part.mesh()) / Integer.BYTES))
                    .putInt(part.gpu().baseVertex(part.mesh()))
                    .putInt(run.start());
        }
        commands.flip();
        if (indirectBuffer == 0) {
            indirectBuffer = GL15.glGenBuffers();
            NativeGlObjects.created();
        }
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, indirectBuffer);
        GL15.glBufferData(GL40.GL_DRAW_INDIRECT_BUFFER, commands, GL15.GL_STREAM_DRAW);
        GL43.glMultiDrawElementsIndirect(GL11.GL_TRIANGLES, GL11.GL_UNSIGNED_INT, 0L, runs.size(), 0);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
        drawCalls++;
    }

    /** Passe 5 : l'émission des meshes qui émettent, leur texture d'émission ou du blanc. */
    private void drawEmission(List<Part> parts, Environment environment) {
        NativeShaders.Program program = null;
        ShaderVariant current = null;
        for (InstanceRuns.Run run : runs(parts)) {
            Part part = parts.get(run.start());
            if (!part.asset().emits(part.rank())) {
                continue;
            }
            ShaderVariant wanted = part.variant(ShaderVariant.BASE);
            if (program == null || !wanted.equals(current)) {
                // Un mesh skinné ou déformé retombe sur la profondeur que sa surface a écrite : même skinning, même champ.
                program = shaders.emission(wanted);
                GlStateManager._glUseProgram(program.id);
                environment.upload(program, false);
                if (part.skinned()) {
                    usePalettes(program);
                }
                current = wanted;
            }
            TextureRegion region = part.asset().emission(part.rank());
            meshUniforms(program, part, region);
            morphUniforms(program, part);
            deformUniforms(program, part);
            float[] emissive = part.look().material().emissiveFactor();
            GL20.glUniform3f(program.uniform("u_emissive_factor"), emissive[0], emissive[1], emissive[2]);
            // La couleur des sommets ne module pas l'émission (sémantique glTF).
            GL20.glUniform1i(program.uniform("u_vertex_color"), 0);
            drawRun(part, run, region);
        }
    }

    /**
     * Prépare un programme skinné : le chemin de sa palette (R-790), et le TBO lié à son unité ; l'unité de
     * l'albedo redevient l'unité active.
     */
    private void usePalettes(NativeShaders.Program program) {
        GL20.glUniform1i(program.uniform("u_palette_ubo"), palettes.ubo() ? 1 : 0);
        palettes.bindForPass();
        RenderSystem.activeTexture(GL13.GL_TEXTURE0 + NativeShaders.ALBEDO_UNIT);
    }

    /**
     * Les cibles de forme d'un mesh posé (R-1261) : leur tampon lié, la place de ses sommets, le poids de chacune ; l'unité de
     * l'albedo redevient l'unité active.
     */
    private void morphUniforms(NativeShaders.Program program, Part part) {
        MorphPart morph = part.morph();
        if (morph == null) {
            return;
        }
        GL20.glUniform2i(program.uniform("u_morph_range"), morph.bias(), morph.shape().asset().span());
        GL20.glUniform4fv(program.uniform("u_morph_weights"), morph.shape().weights());
        morphs.bind(morph.gpu());
        RenderSystem.activeTexture(GL13.GL_TEXTURE0 + NativeShaders.ALBEDO_UNIT);
    }

    /**
     * Les uniformes de déformation d'un mesh posé (C-68) : sa matrice vers l'espace de sa part et son inverse, le décalage
     * de ses sommets dans l'asset, ses normales, et la page de la table des régions que son instance lit.
     */
    private void deformUniforms(NativeShaders.Program program, Part part) {
        DeformPart deform = part.deform();
        if (deform == null || deformGpu == null) {
            return;
        }
        float[] to = deform.draw().toPart();
        float[] from = deform.draw().fromPart();
        float[] rows = new float[24];
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 4; column++) {
                rows[row * 4 + column] = to[column * 3 + row];
                rows[12 + row * 4 + column] = column < 3 ? from[column * 3 + row] : 0.0f;
            }
        }
        GL20.glUniform4fv(program.uniform("u_deform_m"), rows);
        GL20.glUniform1i(program.uniform("u_deform_vertex_bias"), deform.bias());
        GL20.glUniform1i(program.uniform("u_deform_normals"), deform.draw().keepNormals() ? 0 : 1);
        deformGpu.bindPage(deform.page());
    }

    /**
     * Uniformes de lecture des coordonnées de texture d'un mesh : sa plage d'UV, son décalage (la texture qui défile,
     * ADR-217 D6), puis sa tuile.
     */
    private static void meshUniforms(NativeShaders.Program program, Part part, TextureRegion region) {
        GL20.glUniform2f(program.uniform("u_uv_range"), part.mesh().uvMin(), part.mesh().uvSpan());
        float[] scroll = part.scroll();
        GL20.glUniform2f(program.uniform("u_uv_scroll"), scroll[0], scroll[1]);
        if (region == null) {
            GL20.glUniform4f(program.uniform("u_uv_region"), 0.0f, 0.0f, 1.0f, 1.0f);
        } else {
            GL20.glUniform4f(program.uniform("u_uv_region"),
                    region.uOffset(), region.vOffset(), region.uScale(), region.vScale());
        }
    }

    /**
     * Dessine une série de meshes posés de même clé : d'un seul appel instancié si elle atteint le seuil,
     * dessin par dessin sinon (C-65, R-781). Les blocs d'instance de la série se suivent dans le tampon.
     */
    private void drawRun(Part part, InstanceRuns.Run run, TextureRegion region) {
        if (run.instanced()) {
            draw(part, run.start(), run.count(), region);
        } else {
            for (int offset = 0; offset < run.count(); offset++) {
                draw(part, run.start() + offset, 1, region);
            }
        }
    }

    /** Dessine {@code count} instances d'un mesh, depuis son arène, sous les blocs à partir de {@code instance}. */
    private void draw(Part part, int instance, int count, TextureRegion region) {
        bindForDraw(part, region);
        if (part.skinned() && palettes.ubo()) {
            // Repli UBO : le dessin lit sa palette dans sa page (H-04).
            palettes.bindPage(part.palette());
        }
        meshes.pointInstance(instance);
        GL32.glDrawElementsInstancedBaseVertex(
                GL11.GL_TRIANGLES,
                part.mesh().indexCount(),
                GL11.GL_UNSIGNED_INT,
                part.gpu().indexByteOffset(part.mesh()),
                count,
                part.streams() ? part.streamed() : part.gpu().baseVertex(part.mesh()));
        drawCalls++;
    }

    /** Lie l'arène et l'albedo d'un mesh posé, et règle ses faces : ce que tout dessin demande. */
    private void bindForDraw(Part part, TextureRegion region) {
        if (part.streams()) {
            boundVao = meshes.bindSkinned(part.gpu());
        } else if (part.gpu().vao() != boundVao) {
            GL30.glBindVertexArray(part.gpu().vao());
            boundVao = part.gpu().vao();
        }
        bindTexture(NativeShaders.ALBEDO_UNIT, region == null ? VanillaConsumerBackend.NEUTRAL : region.binding());
        if (part.look().doubleSided()) {
            RenderSystem.disableCull();
        } else {
            RenderSystem.enableCull();
        }
        // Une transformation miroir retourne les faces : la face avant change de sens.
        int front = InstanceLayout.mirrors(part.rows()) ? GL11.GL_CW : GL11.GL_CCW;
        if (front != frontFace) {
            GL11.glFrontFace(front);
            frontFace = front;
        }
    }

    /**
     * Lie une texture à une unité, filtrée comme à son téléversement : Minecraft réapplique le
     * filtrage à chaque liaison, comme le fait un type de rendu.
     */
    private void bindTexture(int unit, TextureBinding binding) {
        if (binding.equals(boundTextures[unit])) {
            return;
        }
        AbstractTexture texture =
                Minecraft.getInstance().getTextureManager().getTexture(VanillaTexturePipeline.location(binding.location()));
        // setFilter lie la texture à l'unité active : celle qu'on vise, d'abord.
        RenderSystem.activeTexture(GL13.GL_TEXTURE0 + unit);
        texture.setFilter(binding.blur(), binding.mipmap());
        RenderSystem.bindTexture(texture.getId());
        boundTextures[unit] = binding;
    }

    /** Pose la tuile d'une texture : décalage, puis échelle, en u et en v. */
    private static void regionUniform(NativeShaders.Program program, String name, TextureRegion region) {
        GL20.glUniform4f(program.uniform(name), region.uOffset(), region.vOffset(), region.uScale(), region.vScale());
    }

    /** Referme une passe sur l'état que laissent les {@code RenderType} de Minecraft. */
    private void finish(int activeTexture) {
        if (frontFace != GL11.GL_CCW) {
            GL11.glFrontFace(GL11.GL_CCW);
            frontFace = GL11.GL_CCW;
        }
        GL30.glBindVertexArray(0);
        boundVao = 0;
        BufferUploader.invalidate();
        GlStateManager._glUseProgram(0);
        for (int unit : new int[] {
            NativeShaders.ORM_UNIT, NativeShaders.LIGHTMAP_UNIT, NativeShaders.NORMAL_UNIT, NativeShaders.ALBEDO_UNIT,
            NativeShaders.TORN_ALBEDO_UNIT, NativeShaders.TORN_NORMAL_UNIT, NativeShaders.TORN_ORM_UNIT
        }) {
            RenderSystem.activeTexture(GL13.GL_TEXTURE0 + unit);
            RenderSystem.bindTexture(0);
        }
        palettes.unbind();
        morphs.unbind();
        if (deformGpu != null) {
            deformGpu.unbind();
        }
        RenderSystem.activeTexture(activeTexture);
        Arrays.fill(boundTextures, null);
        RenderSystem.disableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.depthMask(true);
        RenderSystem.disableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.enableCull();
    }

    /**
     * Un mesh posé.
     *
     * @param asset son asset
     * @param gpu l'asset sur le GPU
     * @param mesh le mesh
     * @param rank son rang dans l'asset
     * @param look son apparence
     * @param rows sa transformation, relative à la caméra : les trois lignes du bloc d'instance
     * @param light lumière empaquetée au centre de son assembly
     * @param palette la première matrice de sa palette d'os, ou {@link RenderPrepCodec#NO_PALETTE} : il ne se
     *     skinne pas (C-66)
     * @param looks l'apparence des dessins de son assembly (ADR-163 D3), ou {@code null}
     * @param draw le rang de son dessin dans son assembly
     * @param streamed le premier de ses sommets dans le flux des sommets skinnés au CPU (ADR-192 D3), ou
     *     {@link #NOT_STREAMED}
     * @param deform sa déformation (C-68), ou {@code null} : aucun champ montré ne le touche
     * @param morph ses cibles de forme (R-1261), ou {@code null} : aucune à poids non nul ne le bouge
     */
    private record Part(
            RenderAsset asset,
            NativeMeshes.GpuAsset gpu,
            GeometryTransfer.Mesh mesh,
            int rank,
            MeshLook look,
            float[] rows,
            int light,
            int palette,
            float[] looks,
            int draw,
            int streamed,
            DeformPart deform,
            MorphPart morph) {

        /** {@return la variante de shader du mesh, sur {@code base} : les cibles de forme, le skinning, la déformation} */
        ShaderVariant variant(ShaderVariant base) {
            ShaderVariant skin = skinned() ? base.with(ShaderVariant.Define.SKINNED) : base;
            ShaderVariant shaped = morph == null ? skin : skin.with(ShaderVariant.Define.MORPHED);
            return deform == null ? shaped : deform.kind().on(shaped);
        }

        /** {@return un rang qui groupe les dessins de même déformation, pour que leurs séries se suivent} */
        int deformOrder() {
            return deform == null ? -1 : deform.page() * 4 + deform.kind().ordinal();
        }

        /** {@return le décalage de texture de son dessin, {@code {u, v}}} */
        float[] scroll() {
            return NodeLooks.scroll(looks, draw);
        }

        /** {@return vrai si le mesh se skinne au GPU : il l'est, et son assembly porte une palette} */
        boolean skinned() {
            return palette != RenderPrepCodec.NO_PALETTE;
        }

        /** {@return vrai si le mesh se dessine depuis le flux des sommets skinnés au CPU} */
        boolean streams() {
            return streamed != NOT_STREAMED;
        }
    }

    /**
     * La déformation d'un mesh posé.
     *
     * @param kind sa variante : plastique et élastique, ou de plus un résidu de sommet
     * @param draw sa matrice de part et son inverse, ses normales
     * @param page la page de la table des régions où sont les enregistrements de son assembly
     * @param offset le rang de son premier enregistrement dans cette page : le {@code deform_offset} de son bloc d'instance
     * @param bias ce qu'il faut ajouter à {@code gl_VertexID} pour avoir le rang du sommet dans l'asset
     */
    private record DeformPart(DeformAsset.Kind kind, DeformAsset.Draw draw, int page, int offset, int bias) {}

    /**
     * Les cibles de forme d'un mesh posé.
     *
     * @param gpu leur tampon
     * @param shape leur poids à cette frame
     * @param bias ce qu'il faut ajouter à {@code gl_VertexID} pour avoir la place du sommet dans l'en-tête du tampon
     */
    private record MorphPart(NativeMorphs.Held gpu, MorphAsset.Shape shape, int bias) {}

    /**
     * Ce qui vaut pour toute une passe : la vue, la lumière du monde, le brouillard, la lightmap.
     *
     * @param projection projection de la frame
     * @param view vue : celle de Minecraft, puis la rotation de la caméra
     * @param light soleil ou lune
     * @param sky ciel de l'hémisphère ambiant, en part de la lumière que porte la lightmap
     * @param ground sol de l'hémisphère ambiant, idem
     * @param fogColor couleur du brouillard, gamma, et son opacité
     * @param fogStart début du brouillard
     * @param fogEnd fin du brouillard
     * @param fogShape forme du brouillard : sphère 0, cylindre 1
     * @param lightmap texture de la lightmap de Minecraft
     */
    private record Environment(
            Matrix4f projection,
            Matrix4f view,
            WorldLight.Light light,
            float[] sky,
            float[] ground,
            float[] fogColor,
            float fogStart,
            float fogEnd,
            int fogShape,
            int lightmap) {

        static Environment of(Frame frame) {
            Minecraft minecraft = Minecraft.getInstance();
            ClientLevel level = minecraft.level;
            float partialTick = frame.partialTick();
            Matrix4f view = new Matrix4f(RenderSystem.getModelViewMatrix()).mul(frame.pose().last().pose());
            WorldLight.Light light = WorldLight.direct(
                    level.getTimeOfDay(partialTick),
                    level.getSkyDarken(partialTick),
                    level.getMoonBrightness(),
                    level.getRainLevel(partialTick),
                    level.dimensionType().hasSkyLight());
            Vec3 sky = level.getSkyColor(frame.camera(), partialTick);
            float[] fog = RenderSystem.getShaderFogColor().clone();
            WorldLight.Hemisphere ambient = WorldLight.hemisphere(sky.x, sky.y, sky.z, fog);
            return new Environment(
                    new Matrix4f(RenderSystem.getProjectionMatrix()),
                    view,
                    light,
                    new float[] {ambient.sky(), ambient.sky(), ambient.sky()},
                    new float[] {ambient.ground(), ambient.ground(), ambient.ground()},
                    fog,
                    RenderSystem.getShaderFogStart(),
                    RenderSystem.getShaderFogEnd(),
                    RenderSystem.getShaderFogShape().getIndex(),
                    lightmapTexture(minecraft));
        }

        /**
         * {@return la texture de la lightmap} Minecraft ne la donne qu'en l'installant comme texture
         * de shader : elle l'est, le temps de lire son nom, puis l'état d'avant revient.
         */
        private static int lightmapTexture(Minecraft minecraft) {
            int previous = RenderSystem.getShaderTexture(NativeShaders.LIGHTMAP_UNIT);
            minecraft.gameRenderer.lightTexture().turnOnLightLayer();
            int lightmap = RenderSystem.getShaderTexture(NativeShaders.LIGHTMAP_UNIT);
            RenderSystem.setShaderTexture(NativeShaders.LIGHTMAP_UNIT, previous);
            return lightmap;
        }

        /**
         * Pose les uniformes de la passe sur le programme lié.
         *
         * @param lit vrai pour un programme de surface : lumière et ambiante en plus
         */
        void upload(NativeShaders.Program program, boolean lit) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                FloatBuffer matrix = stack.mallocFloat(16);
                GL20.glUniformMatrix4fv(program.uniform("u_projection"), false, projection.get(matrix));
                GL20.glUniformMatrix4fv(program.uniform("u_view"), false, view.get(matrix));
            }
            GL20.glUniform1f(program.uniform("u_fog_start"), fogStart);
            GL20.glUniform1f(program.uniform("u_fog_end"), fogEnd);
            GL20.glUniform1i(program.uniform("u_fog_shape"), fogShape);
            if (lit) {
                float[] direction = light.direction();
                float[] color = light.color();
                GL20.glUniform3f(program.uniform("u_light_direction"), direction[0], direction[1], direction[2]);
                GL20.glUniform3f(program.uniform("u_light_color"), color[0], color[1], color[2]);
                GL20.glUniform3f(program.uniform("u_sky_color"), sky[0], sky[1], sky[2]);
                GL20.glUniform3f(program.uniform("u_ground_color"), ground[0], ground[1], ground[2]);
                GL20.glUniform4f(program.uniform("u_fog_color"), fogColor[0], fogColor[1], fogColor[2], fogColor[3]);
            }
        }
    }

    /**
     * Les horodatages GPU d'OpenGL 3.3 ({@code glQueryCounter} sur {@code GL_TIMESTAMP}), que le
     * backend demande déjà (§19.2). Ce sont des objets GL : comptés, ils doivent tous être rendus à la
     * fermeture (R-744).
     */
    private static final class GlTimestamps implements GpuPassTimings.Queries {

        @Override
        public int create() {
            int query = GL15.glGenQueries();
            NativeGlObjects.created();
            return query;
        }

        @Override
        public void stamp(int query) {
            GL33.glQueryCounter(query, GL33.GL_TIMESTAMP);
        }

        @Override
        public boolean ready(int query) {
            return GL15.glGetQueryObjecti(query, GL15.GL_QUERY_RESULT_AVAILABLE) != GL11.GL_FALSE;
        }

        @Override
        public long nanos(int query) {
            return GL33.glGetQueryObjecti64(query, GL15.GL_QUERY_RESULT);
        }

        @Override
        public void delete(int query) {
            GL15.glDeleteQueries(query);
            NativeGlObjects.deleted();
        }
    }
}
