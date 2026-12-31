package dev.axion.forge.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.axion.bootstrap.BootstrapOutcome;
import dev.axion.debug.DebugGeometry;
import dev.axion.debug.DebugOverlays;
import dev.axion.debug.NativeDebugLoader;
import dev.axion.forge.AssemblyRuntime;
import dev.axion.forge.AxionEntity;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.net.Interpolation;
import dev.axion.world.DimensionId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Overlays de debug des assemblies (C-67, ADR-121 et son amendement A1).
 *
 * <p>Une fois par tick client, demande au natif la géométrie des overlays allumés ; à chaque
 * frame, la dessine en lignes vanilla ({@code RenderType.lines()}, R-741). Une plage en repère
 * du corps se pose à la pose interpolée de son assembly — celle de son maillage
 * ({@link AssemblyPlacement}). Une plage en repère d'origine se pose à la caméra de l'appel
 * moins la caméra courante, en {@code double} : ce sont les données du dernier pas, qui peuvent
 * avoir un tick de retard sur le maillage interpolé.
 *
 * <p>Les overlays de l'animation — {@code bones}, {@code nodes}, {@code pivots} — viennent du contexte
 * de rendu, à chaque frame après son culling : la pose que cette frame a donnée à chaque instance
 * animée, en repère d'origine relatif à sa caméra (ADR-155, tranche 6b). Ils se dessinent à travers
 * les maillages ({@link AxionRenderTypes#XRAY_LINES}) : un os est dans la peau qu'il porte.
 *
 * <p>Couleurs : {@code colliders} selon le corps ({@link #COLLIDERS_LEGEND}), les autres
 * overlays une couleur chacun ({@link #legendOf}).
 *
 * <p>Éteint, un overlay ne coûte qu'un test de drapeau par tick et par frame : aucun appel
 * natif, aucun tampon, aucun draw call (R-800, R-2280). Tick et rendu ont lieu sur le même
 * thread client : l'état n'a pas besoin de verrou.
 */
final class DebugOverlayRenderer {

    /** Ce que {@code parts}, les zones et {@code impacts} ont dessiné à la dernière image (ADR-249). */
    private final Map<DebugOverlays.Overlay, Integer> damageDrawn =
            new java.util.EnumMap<>(DebugOverlays.Overlay.class);

    private static final Logger LOGGER = LoggerFactory.getLogger("axion");

    /**
     * Budget de segments par appel natif. Valeur de conception, pas une mesure : de quoi
     * tracer plus d'un millier de boîtes autour de la caméra. Au-delà, les corps les plus
     * lointains sont omis, et l'omission est dite (ADR-121). Le coût réel se mesurera avec le
     * banc de C-72.
     */
    static final int MAX_SEGMENTS = 16_384;

    /** Couleur d'un corps dynamique éveillé (RGB). */
    static final int AWAKE = 0x33FF4D;

    /** Couleur d'un corps dynamique endormi (RGB). */
    static final int SLEEPING = 0x7388BF;

    /** Couleur d'un corps statique (RGB). */
    static final int STATIC = 0xFF991A;

    /** Couleur d'un corps cinématique (RGB). */
    static final int KINEMATIC = 0xFF4DFF;

    /** Légende des couleurs de l'overlay {@code colliders}, telle que la commande l'affiche. */
    static final String COLLIDERS_LEGEND =
            "vert : actif, gris-bleu : endormi, orange : statique, magenta : cinématique";

    /** Couleur de l'overlay {@code aabb} (RGB). */
    static final int AABB_COLOR = 0x33E6FF;

    /** Couleurs des axes x, y et z de l'overlay {@code bodies} (RGB). */
    static final int[] AXIS_COLORS = {0xFF3333, 0x33FF4D, 0x3366FF};

    /** Couleur de l'overlay {@code contacts} (RGB). */
    static final int CONTACT_COLOR = 0xFF3333;

    /** Couleur de l'overlay {@code normals} (RGB). */
    static final int NORMAL_COLOR = 0xFFE633;

    /** Couleur de l'overlay {@code world_tiles} (RGB). */
    static final int TILE_COLOR = 0xB3B3B3;

    /** Couleur d'un joint libre, dans {@code joints} (RGB). */
    static final int JOINT_COLOR = 0x66FF66;

    /** Couleur de la plage d'un joint libre, dans {@code limits} (RGB). */
    static final int LIMIT_COLOR = 0x4D99FF;

    /** Couleur d'un joint grippé, dans {@code joints} et {@code limits} (RGB). */
    static final int JOINT_JAMMED_COLOR = 0xFFB31A;

    /** Couleur d'un joint rompu, dans {@code joints} (RGB). */
    static final int JOINT_BROKEN_COLOR = 0xFF1A66;

    /** Couleur de l'emprise à la pose dessinée, dans {@code network} (RGB). */
    static final int NETWORK_SHOWN = 0x9966FF;

    /** Couleur de l'emprise au dernier état reçu, dans {@code network} (RGB). */
    static final int NETWORK_RECEIVED = 0xFF8000;

    /** Demi-côté de la boîte d'une assembly sans emprise, dans {@code network}, en blocs. */
    static final float NETWORK_NO_BOUNDS = 0.25f;

    /** Couleur de l'overlay {@code center_of_mass} (RGB). */
    static final int MASS_COLOR = 0xFFFFFF;

    /** Couleur de l'overlay {@code bones} (RGB). */
    static final int BONE_COLOR = 0xFFD24D;

    /** Couleur de l'overlay {@code pivots} (RGB). */
    static final int PIVOT_COLOR = 0xFF66CC;

    /** Couleur de l'overlay {@code sensors} : le volume d'un capteur déclaré (ADR-174 D5). */
    static final int SENSOR_COLOR = 0x9966FF;

    /** Couleur de l'overlay {@code seats} : l'occupant mis à l'échelle et son œil (ADR-177 D1). */
    static final int SEAT_COLOR = 0xFFAA33;

    /** Largeur et hauteur de la boîte d'un joueur debout, en blocs : celle que l'échelle d'un occupant ne touche pas. */
    static final float PLAYER_WIDTH = 0.6f;

    static final float PLAYER_HEIGHT = 1.8f;

    /** La hauteur des yeux d'un joueur debout, et son décalage de monture assis, de Minecraft. */
    static final float PLAYER_EYE = 1.62f;

    static final float PLAYER_RIDING_OFFSET = -0.35f;

    /** Demi-longueur des trois traits qui marquent l'œil, en blocs. */
    static final float EYE_MARK = 0.12f;

    /** Couleur de l'overlay {@code supports} : le lien d'un joueur porté à son corps (ADR-178). */
    static final int SUPPORT_COLOR = 0x33FFCC;

    /** Ticks entre deux lectures de la table des grappes quand {@code clusters} est allumé : une demi-seconde (ADR-207 D6). */
    static final int CLUSTER_REFRESH_TICKS = 10;

    /** Segments d'un cercle de capteur sphérique. */
    static final int SENSOR_CIRCLE_SEGMENTS = 24;

    /** En deçà, un segment n'a pas de direction : le shader de lignes ne saurait l'épaissir. */
    private static final float MIN_SEGMENT_LENGTH = 1e-6f;

    private final DebugOverlays overlays;

    /** Lecteur adossé au contexte natif ; créé au premier besoin, {@code null} sans natif. */
    private NativeDebugLoader loader;

    /** Géométrie du dernier tick, en repère des corps. */
    private DebugGeometry geometry = DebugGeometry.empty();

    /** Géométrie des overlays de l'animation à la dernière frame, en repère d'origine (ADR-155, tranche 6b). */
    private DebugGeometry animation = DebugGeometry.empty();

    /** Omission faute de budget déjà dite depuis l'allumage : une fois. */
    private boolean truncationReported;

    /** Assemblies que {@code network} a dessinées à la dernière image. */
    private int networkDrawn;

    /** Assemblies que {@code lod} et {@code culling} ont dessinées à la dernière image. */
    private int lodDrawn;
    private int cullingDrawn;

    /** Sockets que {@code sockets} a dessinés à la dernière image. */
    private int socketsDrawn;
    private int sensorsDrawn;
    private int seatsDrawn;
    private int supportsDrawn;
    private int legsDrawn;
    private int clustersDrawn;
    /** Les grappes de la session locale, relues toutes les {@link #CLUSTER_REFRESH_TICKS} ticks (ADR-207 D6). */
    private dev.axion.bridge.SimClusters clusters = dev.axion.bridge.SimClusters.NONE;
    private int clusterTicks;
    /** Les colonnes du couloir des véhicules, relues toutes les {@link #CLUSTER_REFRESH_TICKS} ticks (ADR-212 D8). */
    private List<dev.axion.forge.TrajectoryRuntime.OverlayColumn> trajectory = List.of();
    private int trajectoryTicks;
    private int trajectoryDrawn;
    private int railsDrawn;
    private int forcesDrawn;
    private int thrustDrawn;

    /** Couleur de l'emprise d'une assembly retenue, dans {@code culling} (RGB). */
    static final int CULLING_KEPT = 0x40E040;

    /** Couleur de l'emprise d'une assembly écartée, dans {@code culling} (RGB). */
    static final int CULLING_REJECTED = 0xFF3030;

    /** Couleur de l'emprise selon le niveau de détail, dans {@code lod} (RGB) : 0, 1, 2, puis au-delà. */
    static final int[] LOD_COLORS = {0x20C0A0, 0xE0E040, 0xFF9020, 0xFF3030};

    /** Échec natif déjà dit depuis l'allumage : une fois. */
    private boolean failureReported;

    /**
     * @param overlays overlays allumés, que la commande client modifie
     */
    DebugOverlayRenderer(DebugOverlays overlays) {
        this.overlays = overlays;
    }

    /**
     * Fin de tick client : (re)demande la géométrie des overlays allumés.
     *
     * <p>Un seul appel natif par tick, pas par frame : en repère des corps, la géométrie ne
     * change qu'avec leur forme, et l'attente du verrou de session se limite à cet appel
     * (ADR-121).
     *
     * @param runtime runtime d'AXION, ou {@code null} avant la construction du mod
     * @param minecraft client
     */
    void tick(AxionRuntime runtime, Minecraft minecraft) {
        refreshClusters(runtime, minecraft);
        refreshTrajectory(minecraft);
        // Le natif ne reçoit que les siens : network se dessine en Java, et un bit inconnu y serait refusé.
        long mask = overlays.nativeMask();
        if (mask == 0L) {
            reset();
            return;
        }
        ClientLevel level = minecraft.level;
        Camera camera = minecraft.gameRenderer.getMainCamera();
        NativeDebugLoader source = loader(runtime);
        if (level == null || !camera.isInitialized() || source == null) {
            geometry = DebugGeometry.empty();
            return;
        }
        Vec3 eye = camera.getPosition();
        NativeDebugLoader.Fetched fetched = source.fetch(
                mask,
                DimensionId.of(level.dimension().location().toString()),
                eye.x,
                eye.y,
                eye.z,
                MAX_SEGMENTS);
        if (!fetched.ok()) {
            geometry = DebugGeometry.empty();
            if (!failureReported) {
                failureReported = true;
                LOGGER.warn("AXION : géométrie de debug refusée par le natif (code {})", fetched.code());
            }
            return;
        }
        geometry = fetched.geometry();
        reportTruncation(geometry, minecraft);
    }

    /**
     * Après le culling d'une frame : (re)demande au contexte de rendu la géométrie des overlays de l'animation
     * allumés, à la pose que cette frame a donnée à chaque instance animée (ADR-155, tranche 6b). Un appel par
     * frame, l'animation changeant à chaque image, et seulement si l'un d'eux est allumé (R-2280). L'appel ne
     * prend pas le verrou de session (ADR-154 D2).
     *
     * @param runtime runtime d'AXION, ou {@code null} avant la construction du mod
     * @param camera la caméra de la frame, celle de ses candidats
     */
    void animate(AxionRuntime runtime, Vec3 camera) {
        long mask = overlays.renderMask();
        NativeDebugLoader source = mask == 0L ? null : loader(runtime);
        if (source == null) {
            animation = DebugGeometry.empty();
            return;
        }
        NativeDebugLoader.Fetched fetched = source.fetchAnimation(mask, camera.x, camera.y, camera.z, MAX_SEGMENTS);
        if (!fetched.ok()) {
            animation = DebugGeometry.empty();
            if (!failureReported) {
                failureReported = true;
                LOGGER.warn("AXION : géométrie de l'animation refusée par le natif (code {})", fetched.code());
            }
            return;
        }
        animation = fetched.geometry();
        reportTruncation(animation, Minecraft.getInstance());
    }

    /** Aucun culling à cette frame : rien de l'animation à tracer. */
    void forgetAnimation() {
        animation = DebugGeometry.empty();
    }

    /** Dit, une fois depuis l'allumage, que le budget a omis des plages. */
    private void reportTruncation(DebugGeometry fetched, Minecraft minecraft) {
        if (fetched.truncated() && !truncationReported) {
            truncationReported = true;
            String line = fetched.omittedRanges() + " plage(s) omise(s) par les overlays de debug, au-delà de "
                    + MAX_SEGMENTS + " segments : les plus lointaines de la caméra";
            LOGGER.warn("AXION : {}", line);
            if (minecraft.player != null) {
                minecraft.player.displayClientMessage(Component.literal("AXION : " + line), false);
            }
        }
    }

    /** Vrai tant qu'une image a pu compter ce qu'elle dessinait : la première image éteinte remet les comptes à zéro. */
    private boolean counted;

    /** {@return vrai si les comptes sont ceux d'une image où un overlay était allumé} */
    boolean counted() {
        return counted;
    }

    /**
     * Remet à zéro ce que la dernière image a dessiné, qu'une assembly soit à dessiner ou non.
     *
     * @param on vrai si un overlay est allumé à cette image
     */
    void beginFrame(boolean on) {
        counted = on;
        networkDrawn = 0;
        lodDrawn = 0;
        cullingDrawn = 0;
        socketsDrawn = 0;
        sensorsDrawn = 0;
        seatsDrawn = 0;
        supportsDrawn = 0;
        legsDrawn = 0;
        clustersDrawn = 0;
        trajectoryDrawn = 0;
        railsDrawn = 0;
        forcesDrawn = 0;
        thrustDrawn = 0;
        damageDrawn.clear();
    }

    /**
     * Dessine les overlays allumés sur les assemblies de la frame, après {@link #beginFrame}.
     *
     * @param frame contexte de la frame, assemblies comprises
     */
    void draw(RenderBackend.Frame frame) {
        boolean parts = overlays.isOn(DebugOverlays.Overlay.PARTS);
        boolean zones = overlays.isOn(DebugOverlays.Overlay.DAMAGE_ZONES);
        boolean subzones = overlays.isOn(DebugOverlays.Overlay.SUBZONES);
        boolean impacts = overlays.isOn(DebugOverlays.Overlay.IMPACTS);
        boolean forces = overlays.isOn(DebugOverlays.Overlay.FORCES);
        boolean supports = overlays.isOn(DebugOverlays.Overlay.SUPPORTS);
        boolean legsOn = overlays.isOn(DebugOverlays.Overlay.LEGS);
        boolean clustersOn = overlays.isOn(DebugOverlays.Overlay.CLUSTERS);
        boolean trajectoryOn = overlays.isOn(DebugOverlays.Overlay.TRAJECTORY);
        boolean railsOn = overlays.isOn(DebugOverlays.Overlay.RAILS);
        boolean seats = overlays.isOn(DebugOverlays.Overlay.SEATS);
        boolean sensors = overlays.isOn(DebugOverlays.Overlay.SENSORS);
        boolean network = overlays.isOn(DebugOverlays.Overlay.NETWORK);
        boolean lod = overlays.isOn(DebugOverlays.Overlay.LOD);
        boolean culled = overlays.isOn(DebugOverlays.Overlay.CULLING);
        boolean sockets = overlays.isOn(DebugOverlays.Overlay.SOCKETS);
        if (overlays.mask() == 0L || (geometry.ranges().isEmpty() && animation.ranges().isEmpty() && !network && !lod
                && !culled && !sockets && !sensors && !seats && !supports && !forces && !clustersOn
                && !trajectoryOn && !railsOn && !legsOn && !parts && !zones && !subzones && !impacts)) {
            return;
        }
        RenderType type = RenderType.lines();
        VertexConsumer out = null;
        PoseStack pose = frame.pose();
        Vector3f scratch = new Vector3f();
        // Repère du corps : à la pose interpolée de chaque assembly, comme son maillage.
        for (RenderBackend.Assembly assembly : frame.assemblies()) {
            AxionEntity entity = assembly.entity();
            List<DebugGeometry.Range> ranges = geometry.bodyRangesOf(
                    AssemblyRuntime.handleIndexOf(entity), AssemblyRuntime.GENERATION);
            if (ranges.isEmpty()) {
                continue;
            }
            if (out == null) {
                out = frame.buffers().getBuffer(type);
            }
            pose.pushPose();
            AssemblyPlacement.of(frame.partialTick(), entity).apply(pose, frame.camera());
            PoseStack.Pose last = pose.last();
            for (DebugGeometry.Range range : ranges) {
                emitRange(out, last.pose(), last.normal(), scratch, range);
            }
            pose.popPose();
        }
        // Repère d'origine : la caméra de l'appel moins la caméra courante, en double.
        if (!geometry.originRanges().isEmpty()) {
            if (out == null) {
                out = frame.buffers().getBuffer(type);
            }
            Vec3 eye = frame.camera();
            pose.pushPose();
            pose.translate(geometry.originX() - eye.x, geometry.originY() - eye.y, geometry.originZ() - eye.z);
            PoseStack.Pose last = pose.last();
            for (DebugGeometry.Range range : geometry.originRanges()) {
                emitRange(out, last.pose(), last.normal(), scratch, range);
            }
            pose.popPose();
        }
        List<DebugDamageDraw.Label> labels = new java.util.ArrayList<>();
        out = drawDamage(frame, out, type, scratch, labels, parts, zones, subzones, impacts);
        if (network) {
            out = drawNetwork(frame, out, type, scratch);
        }
        if (lod || culled) {
            out = drawCulling(frame, out, type, scratch, lod, culled);
        }
        if (sockets) {
            out = drawSockets(frame, out, type, scratch);
        }
        if (sensors) {
            out = drawSensors(frame, out, type, scratch);
        }
        if (seats) {
            out = drawSeats(frame, out, type, scratch);
        }
        if (supports) {
            out = drawSupports(frame, out, type, scratch);
        }
        if (legsOn) {
            out = drawLegs(frame, out, type, scratch);
        }
        if (clustersOn) {
            out = drawClusters(frame, out, type, scratch);
        }
        if (trajectoryOn) {
            out = drawTrajectory(frame, out, type, scratch);
        }
        if (railsOn) {
            out = drawRails(frame, out, type, scratch);
        }
        if (out != null) {
            frame.buffers().endBatch(type);
        }
        if (network) {
            drawDivergences(frame);
        }
        // forces : les flèches partent souvent de l'intérieur d'un corps (son origine, son centre de masse) ; elles se
        // voient à travers les maillages, comme les overlays de l'animation.
        List<dev.axion.debug.ForceArrows.Arrow> arrows = forces ? forceArrows(frame) : List.of();
        if (!arrows.isEmpty()) {
            RenderType xray = AxionRenderTypes.XRAY_LINES;
            VertexConsumer lines = frame.buffers().getBuffer(xray);
            Vec3 eye = frame.camera();
            PoseStack.Pose last = pose.last();
            for (dev.axion.debug.ForceArrows.Arrow arrow : arrows) {
                emit(lines, last.pose(), last.normal(), scratch,
                        dev.axion.debug.ForceArrows.segments(arrow, eye.x, eye.y, eye.z), arrow.rgb());
            }
            frame.buffers().endBatch(xray);
            forcesDrawn = arrows.size();
            thrustDrawn = (int) arrows.stream().filter(arrow -> arrow.label().startsWith("poussée ")).count();
            arrows.forEach(arrow -> labels.add(new DebugDamageDraw.Label(
                    arrow.to()[0], arrow.to()[1] + 0.2, arrow.to()[2], arrow.label(), arrow.rgb())));
        }
        if (!labels.isEmpty()) {
            drawLabels(frame, labels);
        }
        // L'animation, à travers les maillages : la caméra de sa frame moins la caméra courante, en double.
        if (!animation.originRanges().isEmpty()) {
            RenderType xray = AxionRenderTypes.XRAY_LINES;
            VertexConsumer lines = frame.buffers().getBuffer(xray);
            Vec3 eye = frame.camera();
            pose.pushPose();
            pose.translate(animation.originX() - eye.x, animation.originY() - eye.y, animation.originZ() - eye.z);
            PoseStack.Pose last = pose.last();
            for (DebugGeometry.Range range : animation.originRanges()) {
                emitRange(lines, last.pose(), last.normal(), scratch, range);
            }
            pose.popPose();
            frame.buffers().endBatch(xray);
        }
    }

    /**
     * {@code forces} (31.4, ADR-204 D10) : pour chaque assembly dessinée, la poussée de chaque propulseur, à son node et le
     * long de son axe, et les forces et couples que ses contrôleurs ont posés au dernier tick, de la couleur du mod.
     */
    private static List<dev.axion.debug.ForceArrows.Arrow> forceArrows(RenderBackend.Frame frame) {
        List<dev.axion.debug.ForceArrows.Arrow> arrows = new java.util.ArrayList<>();
        for (RenderBackend.Assembly assembly : frame.assemblies()) {
            AxionEntity entity = assembly.entity();
            AxionEntity.RenderPose shown = entity.renderPose(frame.partialTick());
            dev.axion.definition.Definition definition = entity.readDefinition();
            // Les niveaux de l'état dessiné, interpolé ou prédit, comme la flamme : netState() n'est rempli qu'au serveur.
            if (definition != null) {
                float[] levels = shown.vehicle().thrusters();
                List<com.google.gson.JsonObject> thrusters = dev.axion.definition.Thrusters.declared(definition.root());
                List<String> nodes = entity.assetNodeNames();
                for (int rank = 0; rank < Math.min(levels.length, thrusters.size()); rank++) {
                    com.google.gson.JsonObject thruster = thrusters.get(rank);
                    dev.axion.seat.SeatPlacement.Pose at = thruster.get("node") == null ? null
                            : entity.nodePoseAt(nodes.indexOf(thruster.get("node").getAsString()), shown);
                    if (at == null) {
                        continue;
                    }
                    double[] axis = {0.0, 0.0, -1.0};
                    if (thruster.get("axis") instanceof com.google.gson.JsonArray declared && declared.size() == 3) {
                        axis = new double[] {declared.get(0).getAsDouble(), declared.get(1).getAsDouble(),
                            declared.get(2).getAsDouble()};
                        double norm = Math.sqrt(axis[0] * axis[0] + axis[1] * axis[1] + axis[2] * axis[2]);
                        axis = norm > 1.0e-3 ? new double[] {axis[0] / norm, axis[1] / norm, axis[2] / norm} : axis;
                    }
                    float[] q = at.rotation();
                    dev.axion.debug.ForceArrows.Arrow arrow = dev.axion.debug.ForceArrows.ofThruster(
                            new double[] {at.x(), at.y(), at.z()}, new double[] {q[0], q[1], q[2], q[3]}, axis,
                            levels[rank], thruster.get("name") == null ? "" : thruster.get("name").getAsString());
                    if (arrow != null) {
                        arrows.add(arrow);
                    }
                }
            }
            arrows.addAll(dev.axion.debug.ForceArrows.ofControllers(entity.framePoses(shown), controllerForcesOf(entity)));
        }
        return arrows;
    }

    /**
     * {@return les forces des contrôleurs d'une assembly au dernier tick} Celles que ce client a calculées s'il prédit le
     * véhicule ; sinon, en partie solo, celles du serveur intégré, publiées d'un bloc ; sinon aucune : un client d'un
     * serveur dédié ne les reçoit pas (ADR-204 D6, Q3).
     */
    private static List<dev.axion.entity.ControllerRunner.Force> controllerForcesOf(AxionEntity entity) {
        List<dev.axion.entity.ControllerRunner.Force> own = entity.controllerForces();
        if (!own.isEmpty()) {
            return own;
        }
        net.minecraft.client.server.IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null) {
            return List.of();
        }
        net.minecraft.server.level.ServerLevel level = server.getLevel(entity.level().dimension());
        net.minecraft.world.entity.Entity twin = level == null ? null : level.getEntity(entity.getUUID());
        return twin instanceof AxionEntity serverSide ? serverSide.controllerForces() : List.of();
    }

    /**
     * Les plages natives en repère de part, {@code parts}, les zones et les impacts (ADR-249).
     *
     * @return le tampon, ouvert s'il a fallu dessiner
     */
    private VertexConsumer drawDamage(RenderBackend.Frame frame, VertexConsumer out, RenderType type, Vector3f scratch,
            List<DebugDamageDraw.Label> labels, boolean parts, boolean zones, boolean subzones, boolean impacts) {
        boolean deforms = overlays.isOn(DebugOverlays.Overlay.DEFORM_LATTICE)
                || overlays.isOn(DebugOverlays.Overlay.DEFORM_HEAT) || overlays.isOn(DebugOverlays.Overlay.STRAIN);
        if (!(deforms || parts || zones || subzones || impacts)) {
            return out;
        }
        if (out == null) {
            out = frame.buffers().getBuffer(type);
        }
        DebugDamageDraw draw = new DebugDamageDraw(frame, out, scratch, labels);
        int[] zoneCounts = new int[2];
        for (RenderBackend.Assembly assembly : frame.assemblies()) {
            if (deforms) {
                draw.partRanges(assembly, DebugDamageDraw.rangesOf(geometry, assembly.entity()));
            }
            if (parts) {
                damageDrawn.merge(DebugOverlays.Overlay.PARTS, draw.parts(assembly), Integer::sum);
            }
            if (zones || subzones) {
                draw.zones(assembly, zones, subzones, zoneCounts);
            }
        }
        damageDrawn.put(DebugOverlays.Overlay.DAMAGE_ZONES, zoneCounts[0]);
        damageDrawn.put(DebugOverlays.Overlay.SUBZONES, zoneCounts[1]);
        ClientLevel level = Minecraft.getInstance().level;
        if (impacts && level != null) {
            damageDrawn.put(DebugOverlays.Overlay.IMPACTS, draw.impacts(
                    dev.axion.debug.ImpactTrail.SHARED.alive(System.nanoTime()),
                    level.dimension().location().toString()));
        }
        damageDrawn.values().removeIf(count -> count == 0);
        return out;
    }

    /** {@return ce que {@code parts}, les zones et {@code impacts} ont dessiné à la dernière image} */
    Map<DebugOverlays.Overlay, Integer> damageDrawn() {
        return damageDrawn;
    }

    /** Écrit des textes dans le monde, face à la caméra et à travers les maillages. */
    private static void drawLabels(RenderBackend.Frame frame, List<DebugDamageDraw.Label> labels) {
        Minecraft minecraft = Minecraft.getInstance();
        net.minecraft.client.gui.Font font = minecraft.font;
        org.joml.Quaternionf facing = minecraft.gameRenderer.getMainCamera().rotation();
        Vec3 eye = frame.camera();
        for (DebugDamageDraw.Label label : labels) {
            drawLabel(frame, font, facing, label.text(), label.x() - eye.x, label.y() - eye.y, label.z() - eye.z, label.rgb());
        }
        frame.buffers().endBatch();
    }

    /** Écrit un texte à un point relatif à la caméra, face à elle et à travers les maillages. */
    private static void drawLabel(RenderBackend.Frame frame, net.minecraft.client.gui.Font font,
            org.joml.Quaternionf facing, String label, double x, double y, double z, int rgb) {
        // Minecraft lit « § » comme un code de couleur, même dans un texte brut (leçon du 2026-12-04).
        String text = label.replace('§', '?');
        PoseStack pose = frame.pose();
        pose.pushPose();
        pose.translate(x, y, z);
        pose.mulPose(facing);
        pose.scale(-0.025f, -0.025f, 0.025f);
        font.drawInBatch(text, -font.width(text) / 2f, 0f, 0xFF000000 | rgb, false, pose.last().pose(),
                frame.buffers(), net.minecraft.client.gui.Font.DisplayMode.SEE_THROUGH, 0, 0xF000F0);
        pose.popPose();
    }

    /**
     * {@code network} (31.4), la divergence de champ : au-dessus de chaque engin dont un instantané du serveur a corrigé la tôle
     * depuis que l'overlay est allumé, combien de fois et dans quelles régions. En partie solo le natif est commun : jamais rien.
     */
    private static void drawDivergences(RenderBackend.Frame frame) {
        boolean drawn = false;
        Minecraft minecraft = Minecraft.getInstance();
        Vec3 eye = frame.camera();
        for (RenderBackend.Assembly assembly : frame.assemblies()) {
            dev.axion.net.FieldDivergences.View seen = ClientDeformation.divergencesOf(assembly.entity().getId());
            AxionEntity.NetworkView view = seen == null ? null : assembly.entity().networkView();
            if (view == null) {
                continue;
            }
            float[] top = view.shown().boundsMax();
            drawLabel(frame, minecraft.font, minecraft.gameRenderer.getMainCamera().rotation(), divergenceLabel(seen),
                    view.shown().x() - eye.x, view.shown().y() - eye.y + (top == null ? 0.0 : top[1]) + 0.4,
                    view.shown().z() - eye.z, NETWORK_DIVERGED);
            drawn = true;
        }
        if (drawn) {
            frame.buffers().endBatch();
        }
    }

    /** {@return l'étiquette des écarts de champ d'un engin} */
    static String divergenceLabel(dev.axion.net.FieldDivergences.View seen) {
        return "champ corrigé par le serveur : " + seen.count() + " fois, région" + (seen.regions().size() > 1 ? "s " : " ")
                + seen.regions().stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(", "));
    }

    /**
     * {@code network} (31.4) : pour chaque assembly, son emprise à la pose dessinée et au dernier état reçu, et le
     * trait de l'une à l'autre — l'écart que l'interpolation tient entre ce qui se voit et ce que le serveur a dit.
     *
     * @return le tampon, ouvert s'il a fallu dessiner
     */
    private VertexConsumer drawNetwork(RenderBackend.Frame frame, VertexConsumer out, RenderType type, Vector3f scratch) {
        Vec3 eye = frame.camera();
        PoseStack.Pose last = frame.pose().last();
        for (RenderBackend.Assembly assembly : frame.assemblies()) {
            AxionEntity.NetworkView view = assembly.entity().networkView();
            if (view == null) {
                continue;
            }
            if (out == null) {
                out = frame.buffers().getBuffer(type);
            }
            float[][] segments = networkSegments(view.shown(), view.received(), eye.x, eye.y, eye.z);
            emit(out, last.pose(), last.normal(), scratch, segments[0], NETWORK_SHOWN);
            emit(out, last.pose(), last.normal(), scratch, segments[1], NETWORK_RECEIVED);
            networkDrawn++;
        }
        return out;
    }

    /** Couleur de l'étiquette des écarts de champ de l'overlay {@code network}. */
    static final int NETWORK_DIVERGED = 0xFF4040;

    /** Longueur des axes du repère d'un socket, en blocs. */
    static final float SOCKET_AXIS = 0.3f;

    /**
     * {@code sockets} (31.4) : le repère de chaque socket de chaque assembly, à sa pose dessinée — là où une attache se
     * prend (ADR-171, axe Diagnostic).
     *
     * @return le tampon, ouvert s'il a fallu dessiner
     */
    private VertexConsumer drawSockets(RenderBackend.Frame frame, VertexConsumer out, RenderType type,
            Vector3f scratch) {
        Vec3 eye = frame.camera();
        PoseStack.Pose last = frame.pose().last();
        for (RenderBackend.Assembly assembly : frame.assemblies()) {
            AxionEntity entity = assembly.entity();
            List<dev.axion.definition.SocketTable.Spec> specs = entity.sockets().sockets();
            if (specs.isEmpty()) {
                continue;
            }
            AxionEntity.RenderPose shown = entity.renderPose(frame.partialTick());
            for (dev.axion.definition.SocketTable.Spec spec : specs) {
                dev.axion.seat.SeatPlacement.Pose at = entity.nodePoseAt(spec.node(), shown);
                if (at == null) {
                    continue;
                }
                if (out == null) {
                    out = frame.buffers().getBuffer(type);
                }
                float[][] axes = socketAxes(at, eye.x, eye.y, eye.z);
                for (int axis = 0; axis < 3; axis++) {
                    emit(out, last.pose(), last.normal(), scratch, axes[axis], AXIS_COLORS[axis]);
                }
                socketsDrawn++;
            }
        }
        return out;
    }

    /**
     * Relit les grappes de la session locale quand l'overlay {@code clusters} est allumé, tous les
     * {@link #CLUSTER_REFRESH_TICKS} ticks : la table vient du natif, sous le verrou de session, et ne change pas à chaque
     * image (ADR-207 D6).
     */
    private void refreshClusters(AxionRuntime runtime, Minecraft minecraft) {
        if (!overlays.isOn(DebugOverlays.Overlay.CLUSTERS) || runtime == null || minecraft.level == null) {
            clusters = dev.axion.bridge.SimClusters.NONE;
            clusterTicks = 0;
            return;
        }
        if (clusterTicks-- > 0) {
            return;
        }
        clusterTicks = CLUSTER_REFRESH_TICKS - 1;
        clusters = runtime.clusters(minecraft.level.dimension().location().toString());
    }

    /**
     * Relit les colonnes du couloir des véhicules quand l'overlay {@code trajectory} est allumé, tous les
     * {@link #CLUSTER_REFRESH_TICKS} ticks (ADR-212 D8) : le plan du serveur intégré, vide sur un serveur distant.
     */
    private void refreshTrajectory(Minecraft minecraft) {
        if (!overlays.isOn(DebugOverlays.Overlay.TRAJECTORY) || minecraft.level == null) {
            trajectory = List.of();
            trajectoryTicks = 0;
            return;
        }
        if (trajectoryTicks-- > 0) {
            return;
        }
        trajectoryTicks = CLUSTER_REFRESH_TICKS - 1;
        trajectory = dev.axion.forge.TrajectoryRuntime.overlay(minecraft.level.dimension().location().toString());
    }

    /** L'overlay {@code trajectory} : chaque colonne du couloir, à la hauteur de la caméra, colorée par son état. */
    private VertexConsumer drawTrajectory(RenderBackend.Frame frame, VertexConsumer out, RenderType type,
            Vector3f scratch) {
        if (trajectory.isEmpty()) {
            return out;
        }
        if (out == null) {
            out = frame.buffers().getBuffer(type);
        }
        Vec3 eye = frame.camera();
        PoseStack.Pose last = frame.pose().last();
        for (dev.axion.forge.TrajectoryRuntime.OverlayColumn column : trajectory) {
            int color = switch (column.state()) {
                case READY -> dev.axion.debug.TrajectoryColumns.READY_COLOR;
                case REQUESTED -> dev.axion.debug.TrajectoryColumns.REQUESTED_COLOR;
                case VOID -> dev.axion.debug.TrajectoryColumns.VOID_COLOR;
            };
            emit(out, last.pose(), last.normal(), scratch,
                    dev.axion.debug.TrajectoryColumns.column(column.x(), column.z(), eye.x, eye.z), color);
            trajectoryDrawn++;
        }
        return out;
    }

    /**
     * L'overlay {@code rails} (ADR-218 D10) : chaque voie du monde en ligne brisée avec ses repères de bout, et un trait à
     * chaque bogie des véhicules de la frame, blanc tenu à sa voie, orange déraillé ou en recherche.
     */
    private VertexConsumer drawRails(RenderBackend.Frame frame, VertexConsumer out, RenderType type, Vector3f scratch) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return out;
        }
        long dimension = dev.axion.world.DimensionId.of(minecraft.level.dimension().location().toString());
        List<dev.axion.world.RailBlockPaths.Path> tracks = dev.axion.forge.RailOverlay.tracks(dimension);
        Vec3 eye = frame.camera();
        PoseStack.Pose last = frame.pose().last();
        for (dev.axion.world.RailBlockPaths.Path path : tracks) {
            float[] lines = dev.axion.debug.RailLines.track(path, eye.x, eye.y, eye.z);
            if (lines.length == 0) {
                continue;
            }
            if (out == null) {
                out = frame.buffers().getBuffer(type);
            }
            emit(out, last.pose(), last.normal(), scratch, lines, dev.axion.debug.RailLines.TRACK_COLOR);
            railsDrawn++;
        }
        for (RenderBackend.Assembly assembly : frame.assemblies()) {
            AxionEntity entity = assembly.entity();
            for (dev.axion.physics.BogieReport bogie : entity.bogieReports()) {
                if (bogie == null || bogie.track() < 0 || bogie.track() >= dev.axion.physics.ModelRailSync.TRACK_BASE
                        || !bogie.onTrack() && !bogie.derailed()) {
                    continue;
                }
                // Le point de la voie sous le bogie : le plus proche de l'assembly.
                double[] at = nearestOnAny(tracks, entity.getX(), entity.getY(), entity.getZ());
                if (at == null) {
                    continue;
                }
                if (out == null) {
                    out = frame.buffers().getBuffer(type);
                }
                emit(out, last.pose(), last.normal(), scratch,
                        dev.axion.debug.RailLines.bogie(at[0], at[1], at[2], eye.x, eye.y, eye.z),
                        bogie.onTrack() && !bogie.derailed() ? dev.axion.debug.RailLines.BOGIE_COLOR
                                : dev.axion.debug.RailLines.LOST_COLOR);
                railsDrawn++;
            }
        }
        return out;
    }

    /** {@return le point d'une des voies le plus proche de {@code (x, y, z)}, ou {@code null} sans voie} */
    private static double[] nearestOnAny(List<dev.axion.world.RailBlockPaths.Path> tracks, double x, double y, double z) {
        double[] best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (dev.axion.world.RailBlockPaths.Path path : tracks) {
            List<dev.axion.world.RailBlockPaths.End> ends = path.ends();
            int segments = path.closed() ? ends.size() : ends.size() - 1;
            for (int i = 0; i < segments; i++) {
                dev.axion.world.RailBlockPaths.End a = ends.get(i);
                dev.axion.world.RailBlockPaths.End b = ends.get((i + 1) % ends.size());
                double dx = b.x() - a.x();
                double dy = b.y() - a.y();
                double dz = b.z() - a.z();
                double span = dx * dx + dy * dy + dz * dz;
                double t = span > 0
                        ? Math.max(0, Math.min(1, ((x - a.x()) * dx + (y - a.y()) * dy + (z - a.z()) * dz) / span)) : 0;
                double px = a.x() + dx * t;
                double py = a.y() + dy * t;
                double pz = a.z() + dz * t;
                double distance = (px - x) * (px - x) + (py - y) * (py - y) + (pz - z) * (pz - z);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = new double[] {px, py, pz};
                }
            }
        }
        return best;
    }

    /** {@return les voies et les bogies dessinés à la dernière frame (ADR-218 D10)} */
    int railsDrawn() {
        return railsDrawn;
    }

    /** {@return les colonnes du couloir dessinées à la dernière frame (ADR-212 D8)} */
    int trajectoryDrawn() {
        return trajectoryDrawn;
    }

    /**
     * L'overlay {@code clusters} : pour chaque grappe de simulation de la dimension, la zone de rebasage autour de son
     * origine flottante, la boîte de son étendue et les axes de l'origine (ADR-207 D6).
     */
    private VertexConsumer drawClusters(RenderBackend.Frame frame, VertexConsumer out, RenderType type, Vector3f scratch) {
        if (clusters.clusters().isEmpty()) {
            return out;
        }
        if (out == null) {
            out = frame.buffers().getBuffer(type);
        }
        Vec3 eye = frame.camera();
        PoseStack.Pose last = frame.pose().last();
        for (dev.axion.bridge.SimClusters.Cluster cluster : clusters.clusters()) {
            emit(out, last.pose(), last.normal(), scratch, dev.axion.debug.ClusterZones.zone(cluster, eye.x, eye.y, eye.z),
                    dev.axion.debug.ClusterZones.ZONE_COLOR);
            emit(out, last.pose(), last.normal(), scratch, dev.axion.debug.ClusterZones.reach(cluster, eye.x, eye.y, eye.z),
                    dev.axion.debug.ClusterZones.REACH_COLOR);
            emit(out, last.pose(), last.normal(), scratch, dev.axion.debug.ClusterZones.axes(cluster, eye.x, eye.y, eye.z),
                    dev.axion.debug.ClusterZones.ZONE_COLOR);
            clustersDrawn++;
        }
        return out;
    }

    /**
     * L'overlay {@code supports} : le joueur local porté, relié de ses pieds à l'origine du corps qui le porte, avec une croix à
     * sa place sur lui, à la pose dessinée (ADR-178, axe Diagnostic).
     */
    private VertexConsumer drawSupports(RenderBackend.Frame frame, VertexConsumer out, RenderType type, Vector3f scratch) {
        net.minecraft.client.player.LocalPlayer player = net.minecraft.client.Minecraft.getInstance().player;
        dev.axion.forge.CarrySupports.Support support = player == null ? null : dev.axion.forge.CarrySupports.of(player);
        double[] local = support == null ? null : support.local();
        if (local == null) {
            return out;
        }
        AxionEntity assembly = support.assembly();
        double[] poses = assembly.framePoses(assembly.renderPose(frame.partialTick()));
        if (poses == null) {
            return out;
        }
        if (out == null) {
            out = frame.buffers().getBuffer(type);
        }
        Vec3 eye = frame.camera();
        PoseStack.Pose last = frame.pose().last();
        double[] place = dev.axion.entity.BodyFrame.toWorld(poses, support.body(), local);
        int at = support.body() * dev.axion.entity.BodyFrame.POSE;
        emit(out, last.pose(), last.normal(), scratch, supportSegments(place,
                new double[] {poses[at], poses[at + 1], poses[at + 2]}, eye.x, eye.y, eye.z), SUPPORT_COLOR);
        supportsDrawn++;
        return out;
    }

    /**
     * L'overlay {@code legs} (ADR-219 D9) : le pied de chaque patte d'un marcheur, en croix, vert s'il porte et orange en l'air,
     * et le polygone d'appui des pieds qui portent, à la pose dessinée de son assembly.
     */
    private VertexConsumer drawLegs(RenderBackend.Frame frame, VertexConsumer out, RenderType type, Vector3f scratch) {
        Vec3 eye = frame.camera();
        PoseStack.Pose last = frame.pose().last();
        for (RenderBackend.Assembly assembly : frame.assemblies()) {
            AxionEntity entity = assembly.entity();
            List<dev.axion.debug.LegFeet.Foot> feet = entity.legFeet(entity.framePoses(entity.renderPose(frame.partialTick())));
            if (feet.isEmpty()) {
                continue;
            }
            if (out == null) {
                out = frame.buffers().getBuffer(type);
            }
            emit(out, last.pose(), last.normal(), scratch, dev.axion.debug.LegFeet.crosses(feet, true, eye.x, eye.y, eye.z),
                    dev.axion.debug.LegFeet.PLANTED_COLOR);
            emit(out, last.pose(), last.normal(), scratch, dev.axion.debug.LegFeet.crosses(feet, false, eye.x, eye.y, eye.z),
                    dev.axion.debug.LegFeet.SWINGING_COLOR);
            emit(out, last.pose(), last.normal(), scratch, dev.axion.debug.LegFeet.polygon(feet, eye.x, eye.y, eye.z),
                    dev.axion.debug.LegFeet.POLYGON_COLOR);
            legsDrawn += feet.size();
        }
        return out;
    }

    /**
     * {@return les segments de {@code supports}, relatifs à la caméra : le trait de la place du joueur à l'origine du corps, puis
     * trois traits en croix à sa place}
     */
    static float[] supportSegments(double[] place, double[] origin, double cameraX, double cameraY, double cameraZ) {
        float x = (float) (place[0] - cameraX);
        float y = (float) (place[1] - cameraY);
        float z = (float) (place[2] - cameraZ);
        return new float[] {
            x, y, z, (float) (origin[0] - cameraX), (float) (origin[1] - cameraY), (float) (origin[2] - cameraZ),
            x - EYE_MARK, y, z, x + EYE_MARK, y, z,
            x, y - EYE_MARK, z, x, y + EYE_MARK, z,
            x, y, z - EYE_MARK, x, y, z + EYE_MARK,
        };
    }

    /**
     * L'overlay {@code seats} : pour chaque siège, l'occupant tel que la definition le règle — sa boîte mise à l'échelle et son
     * œil — et, en gris, la boîte de collision qui ne change pas (ADR-177 D1, axe Diagnostic).
     */
    private VertexConsumer drawSeats(RenderBackend.Frame frame, VertexConsumer out, RenderType type, Vector3f scratch) {
        Vec3 eye = frame.camera();
        PoseStack.Pose last = frame.pose().last();
        for (RenderBackend.Assembly assembly : frame.assemblies()) {
            AxionEntity entity = assembly.entity();
            List<dev.axion.definition.Seating.Occupant> occupants = entity.seatOccupants();
            if (occupants.isEmpty()) {
                continue;
            }
            AxionEntity.RenderPose shown = entity.renderPose(frame.partialTick());
            for (int rank = 0; rank < occupants.size(); rank++) {
                dev.axion.seat.SeatPlacement.Pose at = entity.seatPoseAt(rank, shown);
                if (at == null) {
                    continue;
                }
                if (out == null) {
                    out = frame.buffers().getBuffer(type);
                }
                float[][] marks = seatSegments(at, occupants.get(rank), eye.x, eye.y, eye.z);
                emit(out, last.pose(), last.normal(), scratch, marks[0], SEAT_COLOR);
                emit(out, last.pose(), last.normal(), scratch, marks[1], TILE_COLOR);
                emit(out, last.pose(), last.normal(), scratch, marks[2], SEAT_COLOR);
                seatsDrawn++;
            }
        }
        return out;
    }

    /**
     * {@return les segments de {@code seats} pour un siège, relatifs à la caméra : la boîte de l'occupant mise à l'échelle
     * autour du point du siège, la boîte de collision d'un joueur, qui ne change pas, et trois traits en croix à son œil}
     * Les deux boîtes, comme celle d'un joueur, restent alignées sur le monde ; ses pieds sont au point du siège, plus ou
     * moins le décalage de monture assis, avant l'échelle.
     *
     * @param at la pose monde du node du siège
     * @param occupant ce que le siège règle de son occupant
     * @param cameraX position de la caméra
     * @param cameraY position de la caméra
     * @param cameraZ position de la caméra
     */
    static float[][] seatSegments(dev.axion.seat.SeatPlacement.Pose at, dev.axion.definition.Seating.Occupant occupant,
            double cameraX, double cameraY, double cameraZ) {
        float ox = (float) (at.x() - cameraX);
        float oy = (float) (at.y() - cameraY);
        float oz = (float) (at.z() - cameraZ);
        float offset = occupant.pose() == dev.axion.definition.Seating.Pose.STAND ? 0f : PLAYER_RIDING_OFFSET;
        float scale = occupant.scale();
        float half = PLAYER_WIDTH / 2f;
        float[] scaled = columnSegments(ox, oy + offset * scale, oz, half * scale, PLAYER_HEIGHT * scale);
        float[] collision = columnSegments(ox, oy + offset, oz, half, PLAYER_HEIGHT);
        float ex;
        float ey;
        float ez;
        float[] declared = occupant.eye();
        if (declared != null) {
            float[] q = at.rotation();
            Vector3f turned = new org.joml.Quaternionf(q[0], q[1], q[2], q[3])
                    .transform(new Vector3f(declared[0], declared[1], declared[2]));
            ex = ox + turned.x;
            ey = oy + turned.y;
            ez = oz + turned.z;
        } else {
            ex = ox;
            ey = oy + (PLAYER_EYE + offset) * scale;
            ez = oz;
        }
        float[] cross = {
            ex - EYE_MARK, ey, ez, ex + EYE_MARK, ey, ez,
            ex, ey - EYE_MARK, ez, ex, ey + EYE_MARK, ez,
            ex, ey, ez - EYE_MARK, ex, ey, ez + EYE_MARK,
        };
        return new float[][] {scaled, collision, cross};
    }

    /** {@return les douze arêtes d'une colonne, ses pieds au centre {@code (x, y, z)}, de demi-largeur et de hauteur données} */
    private static float[] columnSegments(float x, float y, float z, float half, float height) {
        float x0 = x - half;
        float x1 = x + half;
        float z0 = z - half;
        float z1 = z + half;
        float y1 = y + height;
        return new float[] {
            x0, y, z0, x1, y, z0, x1, y, z0, x1, y, z1, x1, y, z1, x0, y, z1, x0, y, z1, x0, y, z0,
            x0, y1, z0, x1, y1, z0, x1, y1, z0, x1, y1, z1, x1, y1, z1, x0, y1, z1, x0, y1, z1, x0, y1, z0,
            x0, y, z0, x0, y1, z0, x1, y, z0, x1, y1, z0, x1, y, z1, x1, y1, z1, x0, y, z1, x0, y1, z1,
        };
    }

    /** L'overlay {@code sensors} : le volume de chaque capteur déclaré, à la pose dessinée de son node (ADR-174 D5). */
    private VertexConsumer drawSensors(RenderBackend.Frame frame, VertexConsumer out, RenderType type,
            Vector3f scratch) {
        Vec3 eye = frame.camera();
        PoseStack.Pose last = frame.pose().last();
        for (RenderBackend.Assembly assembly : frame.assemblies()) {
            AxionEntity entity = assembly.entity();
            int[] nodes = entity.sensorNodes();
            if (nodes.length == 0) {
                continue;
            }
            List<dev.axion.definition.Sensors.Sensor> declared = entity.sensorTable().declared();
            AxionEntity.RenderPose shown = entity.renderPose(frame.partialTick());
            for (int rank = 0; rank < nodes.length && rank < declared.size(); rank++) {
                dev.axion.seat.SeatPlacement.Pose at = nodes[rank] < 0 ? null : entity.nodePoseAt(nodes[rank], shown);
                if (at == null) {
                    continue;
                }
                if (out == null) {
                    out = frame.buffers().getBuffer(type);
                }
                dev.axion.definition.Sensors.Sensor sensor = declared.get(rank);
                emit(out, last.pose(), last.normal(), scratch, sensorSegments(at,
                        sensor.shape() == dev.axion.definition.Sensors.Shape.SPHERE, sensor.size(), eye.x, eye.y,
                        eye.z), SENSOR_COLOR);
                sensorsDrawn++;
            }
        }
        return out;
    }

    /**
     * {@return les segments du volume d'un capteur, relatifs à la caméra : les douze arêtes d'une boîte, ou trois cercles
     * d'une sphère dans ses plans, tournés comme son node}
     *
     * @param at la pose monde du node du capteur
     * @param sphere vrai pour une sphère
     * @param size la taille entière de la boîte, ou le rayon de la sphère en premier
     * @param cameraX position de la caméra
     * @param cameraY position de la caméra
     * @param cameraZ position de la caméra
     */
    static float[] sensorSegments(dev.axion.seat.SeatPlacement.Pose at, boolean sphere, float[] size, double cameraX,
            double cameraY, double cameraZ) {
        float[] q = at.rotation();
        org.joml.Quaternionf rotation = new org.joml.Quaternionf(q[0], q[1], q[2], q[3]);
        float ox = (float) (at.x() - cameraX);
        float oy = (float) (at.y() - cameraY);
        float oz = (float) (at.z() - cameraZ);
        java.util.List<float[]> points = new java.util.ArrayList<>();
        if (sphere) {
            float r = size[0];
            for (int plane = 0; plane < 3; plane++) {
                for (int k = 0; k < SENSOR_CIRCLE_SEGMENTS; k++) {
                    for (int end = 0; end < 2; end++) {
                        double angle = 2 * Math.PI * (k + end) / SENSOR_CIRCLE_SEGMENTS;
                        float c = (float) (r * Math.cos(angle));
                        float s = (float) (r * Math.sin(angle));
                        points.add(plane == 0 ? new float[] {0, c, s} : plane == 1 ? new float[] {c, 0, s}
                                : new float[] {c, s, 0});
                    }
                }
            }
        } else {
            float hx = size[0] / 2f;
            float hy = size[1] / 2f;
            float hz = size[2] / 2f;
            for (int axis = 0; axis < 3; axis++) {
                for (int a = -1; a <= 1; a += 2) {
                    for (int b = -1; b <= 1; b += 2) {
                        for (int end = -1; end <= 1; end += 2) {
                            float[] corner = new float[3];
                            corner[axis] = end;
                            corner[(axis + 1) % 3] = a;
                            corner[(axis + 2) % 3] = b;
                            points.add(new float[] {corner[0] * hx, corner[1] * hy, corner[2] * hz});
                        }
                    }
                }
            }
        }
        float[] segments = new float[points.size() * 3];
        Vector3f p = new Vector3f();
        for (int i = 0; i < points.size(); i++) {
            float[] local = points.get(i);
            rotation.transform(p.set(local[0], local[1], local[2]));
            segments[3 * i] = ox + p.x;
            segments[3 * i + 1] = oy + p.y;
            segments[3 * i + 2] = oz + p.z;
        }
        return segments;
    }

    /**
     * {@return les trois axes du repère d'un socket, relatifs à la caméra : x, y, puis z, chacun un segment de
     * {@link #SOCKET_AXIS} depuis son origine, tournés comme lui}
     *
     * @param at la pose monde du socket
     * @param cameraX position de la caméra
     * @param cameraY position de la caméra
     * @param cameraZ position de la caméra
     */
    static float[][] socketAxes(dev.axion.seat.SeatPlacement.Pose at, double cameraX, double cameraY,
            double cameraZ) {
        float[] q = at.rotation();
        org.joml.Quaternionf rotation = new org.joml.Quaternionf(q[0], q[1], q[2], q[3]);
        float ox = (float) (at.x() - cameraX);
        float oy = (float) (at.y() - cameraY);
        float oz = (float) (at.z() - cameraZ);
        float[][] axes = new float[3][];
        for (int axis = 0; axis < 3; axis++) {
            Vector3f tip = new Vector3f(axis == 0 ? SOCKET_AXIS : 0, axis == 1 ? SOCKET_AXIS : 0,
                    axis == 2 ? SOCKET_AXIS : 0);
            rotation.transform(tip);
            axes[axis] = new float[] {ox, oy, oz, ox + tip.x, oy + tip.y, oz + tip.z};
        }
        return axes;
    }

    /**
     * {@return les segments de {@code network} pour une assembly, relatifs à la caméra : d'abord l'emprise à la pose
     * dessinée et le trait vers le dernier état reçu, puis l'emprise à ce dernier état}
     *
     * @param shown pose dessinée
     * @param received dernier état reçu
     * @param cameraX position de la caméra
     * @param cameraY position de la caméra
     * @param cameraZ position de la caméra
     */
    static float[][] networkSegments(Interpolation.Pose shown, Interpolation.Pose received,
            double cameraX, double cameraY, double cameraZ) {
        float[] link = {
            (float) (shown.x() - cameraX), (float) (shown.y() - cameraY), (float) (shown.z() - cameraZ),
            (float) (received.x() - cameraX), (float) (received.y() - cameraY), (float) (received.z() - cameraZ),
        };
        float[] shownBox = box(shown, cameraX, cameraY, cameraZ);
        float[] first = Arrays.copyOf(shownBox, shownBox.length + link.length);
        System.arraycopy(link, 0, first, shownBox.length, link.length);
        return new float[][] {first, box(received, cameraX, cameraY, cameraZ)};
    }

    /** {@return les douze arêtes de l'emprise d'une pose, alignée sur le monde, relatives à la caméra} */
    private static float[] box(Interpolation.Pose pose, double cameraX, double cameraY, double cameraZ) {
        float[] min = pose.boundsMin() != null
                ? pose.boundsMin() : new float[] {-NETWORK_NO_BOUNDS, -NETWORK_NO_BOUNDS, -NETWORK_NO_BOUNDS};
        float[] max = pose.boundsMax() != null
                ? pose.boundsMax() : new float[] {NETWORK_NO_BOUNDS, NETWORK_NO_BOUNDS, NETWORK_NO_BOUNDS};
        float x0 = (float) (pose.x() - cameraX) + min[0];
        float y0 = (float) (pose.y() - cameraY) + min[1];
        float z0 = (float) (pose.z() - cameraZ) + min[2];
        float x1 = (float) (pose.x() - cameraX) + max[0];
        float y1 = (float) (pose.y() - cameraY) + max[1];
        float z1 = (float) (pose.z() - cameraZ) + max[2];
        return new float[] {
            x0, y0, z0, x1, y0, z0, x1, y0, z0, x1, y0, z1, x1, y0, z1, x0, y0, z1, x0, y0, z1, x0, y0, z0,
            x0, y1, z0, x1, y1, z0, x1, y1, z0, x1, y1, z1, x1, y1, z1, x0, y1, z1, x0, y1, z1, x0, y1, z0,
            x0, y0, z0, x0, y1, z0, x1, y0, z0, x1, y1, z0, x1, y0, z1, x1, y1, z1, x0, y0, z1, x0, y1, z1,
        };
    }

    /**
     * {@code lod} et {@code culling} (31.4) : l'emprise de chaque assembly candidate au culling de la frame,
     * colorée par son niveau de détail, ou retenue en vert et écartée en rouge.
     *
     * @return le tampon, ouvert s'il a fallu dessiner
     */
    private VertexConsumer drawCulling(RenderBackend.Frame frame, VertexConsumer out, RenderType type, Vector3f scratch,
            boolean lod, boolean culled) {
        Vec3 eye = frame.camera();
        PoseStack.Pose last = frame.pose().last();
        for (RenderBackend.Assembly assembly : frame.assemblies()) {
            AxionEntity entity = assembly.entity();
            Integer decision = AxionRenderPass.cullingDecision(entity);
            if (decision == null) {
                continue;
            }
            if (out == null) {
                out = frame.buffers().getBuffer(type);
            }
            // L'emprise de l'entité, à la pose dessinée : celle du tick, décalée de l'interpolation.
            AxionEntity.RenderPose pose = entity.renderPose(frame.partialTick());
            var box = entity.getBoundingBox();
            double dx = pose.x() - entity.getX() - eye.x;
            double dy = pose.y() - entity.getY() - eye.y;
            double dz = pose.z() - entity.getZ() - eye.z;
            float[] edges = boxEdges(box.minX + dx, box.minY + dy, box.minZ + dz, box.maxX + dx, box.maxY + dy,
                    box.maxZ + dz);
            if (lod && decision >= 0) {
                emit(out, last.pose(), last.normal(), scratch, edges, lodColor(decision));
                lodDrawn++;
            }
            if (culled) {
                emit(out, last.pose(), last.normal(), scratch, edges, decision >= 0 ? CULLING_KEPT : CULLING_REJECTED);
                cullingDrawn++;
            }
        }
        return out;
    }

    /** {@return la couleur de l'emprise d'un niveau de détail, dans {@code lod}} */
    static int lodColor(int level) {
        return LOD_COLORS[Math.min(Math.max(level, 0), LOD_COLORS.length - 1)];
    }

    /** {@return les douze arêtes d'une boîte, six flottants chacune} */
    static float[] boxEdges(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        float x0 = (float) minX;
        float y0 = (float) minY;
        float z0 = (float) minZ;
        float x1 = (float) maxX;
        float y1 = (float) maxY;
        float z1 = (float) maxZ;
        return new float[] {
            x0, y0, z0, x1, y0, z0, x1, y0, z0, x1, y0, z1, x1, y0, z1, x0, y0, z1, x0, y0, z1, x0, y0, z0,
            x0, y1, z0, x1, y1, z0, x1, y1, z0, x1, y1, z1, x1, y1, z1, x0, y1, z1, x0, y1, z1, x0, y1, z0,
            x0, y0, z0, x0, y1, z0, x1, y0, z0, x1, y1, z0, x1, y0, z1, x1, y1, z1, x0, y0, z1, x0, y1, z1,
        };
    }

    /** {@return les pieds de marcheur que {@code legs} a dessinés à la dernière image (ADR-219 D9)} */
    int legsDrawn() {
        return legsDrawn;
    }

    /** {@return le nombre d'assemblies que {@code lod} a dessinées à la dernière image} */
    int lodDrawn() {
        return lodDrawn;
    }

    /** {@return le nombre d'assemblies que {@code culling} a dessinées à la dernière image} */
    int cullingDrawn() {
        return cullingDrawn;
    }

    /** {@return le nombre de sockets que {@code sockets} a dessinés à la dernière image} */
    int socketsDrawn() {
        return socketsDrawn;
    }

    /** {@return les capteurs dessinés à la dernière frame (ADR-174, axe Diagnostic)} */
    int forcesDrawn() {
        return forcesDrawn;
    }

    /** {@return les flèches de poussée de propulseur dessinées à la dernière frame, parmi {@link #forcesDrawn}} */
    int thrustDrawn() {
        return thrustDrawn;
    }

    int supportsDrawn() {
        return supportsDrawn;
    }

    /** {@return les grappes dessinées à la dernière frame (ADR-207 D6)} */
    int clustersDrawn() {
        return clustersDrawn;
    }

    int seatsDrawn() {
        return seatsDrawn;
    }

    int sensorsDrawn() {
        return sensorsDrawn;
    }

    /** {@return le nombre d'assemblies que {@code network} a dessinées à la dernière image} */
    int networkDrawn() {
        return networkDrawn;
    }

    /**
     * Émet une plage dans la couleur de son overlay ; les axes de {@code bodies} et de {@code nodes}, chacun
     * dans la sienne. Une plage d'un overlay que ce client ne connaît pas est sautée.
     *
     * @return le nombre de segments émis
     */
    static int emitRange(
            VertexConsumer out, Matrix4f position, Matrix3f normal, Vector3f scratch, DebugGeometry.Range range) {
        DebugOverlays.Overlay overlay = DebugOverlays.Overlay.ofRank(range.overlay());
        if (overlay == null) {
            return 0;
        }
        float[] segments = range.segments();
        if (overlay != DebugOverlays.Overlay.BODIES && overlay != DebugOverlays.Overlay.NODES) {
            return emit(out, position, normal, scratch, segments, colorOf(overlay, range.flags()));
        }
        int emitted = 0;
        for (int axis = 0; axis < range.segmentCount(); axis++) {
            int from = axis * DebugGeometry.FLOATS_PER_SEGMENT;
            float[] one = Arrays.copyOfRange(segments, from, from + DebugGeometry.FLOATS_PER_SEGMENT);
            emitted += emit(out, position, normal, scratch, one, AXIS_COLORS[axis % AXIS_COLORS.length]);
        }
        return emitted;
    }

    /**
     * {@return la couleur RGB d'une plage : celle de son overlay ; pour {@code colliders}, celle
     * de son corps}
     *
     * @param overlay overlay de la plage
     * @param flags drapeaux de la plage
     */
    static int colorOf(DebugOverlays.Overlay overlay, int flags) {
        return switch (overlay) {
            case COLLIDERS, BODIES -> colorOf(flags);
            case AABB -> AABB_COLOR;
            case CONTACTS -> CONTACT_COLOR;
            case NORMALS -> NORMAL_COLOR;
            case JOINTS -> jointColorOf(flags, JOINT_COLOR);
            case LIMITS -> jointColorOf(flags, LIMIT_COLOR);
            case RAYCASTS -> CONTACT_COLOR;
            case WHEELS -> TILE_COLOR;
            case SUSPENSION -> NORMAL_COLOR;
            case BONES -> BONE_COLOR;
            case NODES -> AXIS_COLORS[0];
            case PIVOTS -> PIVOT_COLOR;
            case SOCKETS -> AXIS_COLORS[0];
            case SENSORS -> SENSOR_COLOR;
            case SEATS -> SEAT_COLOR;
            case SUPPORTS -> SUPPORT_COLOR;
            case LEGS -> dev.axion.debug.LegFeet.PLANTED_COLOR;
            case CLUSTERS -> dev.axion.debug.ClusterZones.ZONE_COLOR;
            case TRAJECTORY -> dev.axion.debug.TrajectoryColumns.READY_COLOR;
            case RAILS -> dev.axion.debug.RailLines.TRACK_COLOR;
            case FORCES -> dev.axion.debug.ForceArrows.THRUST_COLOR;
            case WORLD_TILES -> TILE_COLOR;
            case CENTER_OF_MASS -> MASS_COLOR;
            case NETWORK -> NETWORK_RECEIVED;
            case LOD -> LOD_COLORS[0];
            case CULLING -> CULLING_KEPT;
            case DEFORM_LATTICE -> dev.axion.debug.DeformColors.lattice(flags);
            case DEFORM_HEAT -> dev.axion.debug.DeformColors.level(flags);
            case STRAIN -> dev.axion.debug.DeformColors.strain(flags);
            case PARTS -> dev.axion.debug.DebugBoxes.stageColor(flags);
            case DAMAGE_ZONES, SUBZONES -> dev.axion.debug.DebugBoxes.zoneColor(flags);
            case IMPACTS -> 0xFF3030;
        };
    }

    /**
     * {@return la couleur RGB d'une plage {@code joints} ou {@code limits} : l'état de son joint, rompu
     * d'abord, puis grippé ; {@code free} sinon (ADR-151 D7)}
     *
     * @param flags drapeaux {@code JOINT_*} de la plage
     * @param free couleur d'un joint libre
     */
    static int jointColorOf(int flags, int free) {
        if ((flags & DebugGeometry.JOINT_BROKEN) != 0) {
            return JOINT_BROKEN_COLOR;
        }
        return (flags & DebugGeometry.JOINT_JAMMED) != 0 ? JOINT_JAMMED_COLOR : free;
    }

    /**
     * {@return la légende des couleurs d'un overlay, telle que la commande l'affiche}
     *
     * @param overlay overlay allumé
     */
    static String legendOf(DebugOverlays.Overlay overlay) {
        return switch (overlay) {
            case COLLIDERS -> COLLIDERS_LEGEND;
            case AABB -> "cyan : la boîte de chaque collider, alignée sur le monde, au dernier pas";
            case BODIES -> "axes du corps : rouge x, vert y, bleu z";
            case CONTACTS -> "rouge : les points de contact du dernier pas";
            case NORMALS -> "jaune : les normales de contact, du premier collider vers le second";
            case JOINTS -> "vert : un joint libre, d'un ancrage à l'autre, avec son axe ; ambre : grippé ; rose :"
                    + " rompu, ses ancrages écartés";
            case LIMITS -> "bleu : la plage permise d'un joint et le trait de sa position ; ambre : resserrée par"
                    + " un grippage";
            case RAYCASTS -> "rouge : le rayon de chaque roue, de son ancrage à son contact ou à sa portée";
            case WHEELS -> "gris : le cercle de chaque roue, à sa position courante";
            case SUSPENSION -> "jaune : de l'ancrage de chaque roue à son centre";
            case BONES -> "or : chaque os d'une instance animée, de son os parent à lui, vu à travers la peau";
            case NODES -> "axes de chaque node d'une instance animée : rouge x, vert y, bleu z";
            case PIVOTS -> "rose : l'origine de chaque node animé, autour de laquelle il tourne";
            case SOCKETS -> "axes de chaque socket, là où une attache se prend : rouge x, vert y, bleu z";
            case SENSORS -> "violet : le volume de chaque capteur déclaré, boîte ou sphère, à son node";
            case SUPPORTS -> "turquoise : de la place du joueur porté à l'origine du corps qui le porte, croix à sa place";
            case CLUSTERS -> "bleu : la zone de rebasage (1 024 blocs) de chaque grappe de simulation autour de son origine,"
                    + " et les axes de cette origine ; or : la boîte de son étendue, la plus grande distance d'un corps";
            case LEGS -> "vert : un pied qui porte ; orange : un pied en l'air ; cyan : le polygone d'appui des pieds qui portent"
                    + ", que le centre de masse doit garder au-dessus de lui";
            case TRAJECTORY -> "le couloir des véhicules, une boîte par colonne de chunks à la hauteur de la caméra : vert,"
                    + " tenue et prête ; orange, demandée et pas encore là ; bleu, laissée, vide sans son chunk ;"
                    + " en partie solo ou sur le serveur intégré seulement";
            case RAILS -> "bleu clair : chaque voie du monde, blocs de rail et sources de mods, de bout en bout, avec la"
                    + " tangente (bleu) et le haut (vert) de chaque bout ; blanc : un bogie tenu à sa voie ; orange : un bogie"
                    + " déraillé ou en recherche";
            case FORCES -> "orange : la poussée de chaque propulseur, à son node ; une couleur par mod : les forces et"
                    + " les couples de ses contrôleurs au dernier tick, nommés par lui ; la longueur sature à 3 blocs";
            case SEATS -> "orange : l'occupant de chaque siège mis à l'échelle, et sa croix à l'œil ; gris : la boîte de"
                    + " collision d'un joueur, que l'échelle ne touche pas";
            case WORLD_TILES -> "gris : les colliders des tuiles du monde";
            case CENTER_OF_MASS -> "blanc : le centre de masse de chaque corps";
            case NETWORK -> "violet : l'emprise à la pose dessinée, interpolée ; orange : au dernier état reçu du"
                    + " serveur ; le trait les relie ; texte rouge : les écarts de champ de déformation que le serveur a corrigés"
                    + " depuis que l'overlay est allumé, sur un serveur distant seulement";
            case LOD -> "l'emprise de chaque assembly dessinée, par niveau de détail : turquoise 0, jaune 1, orange 2,"
                    + " rouge 3 et au-delà";
            case DEFORM_LATTICE -> "gris : la grille de chaque région, déformée ; blanc : du repos à la place de chaque nœud"
                    + " qui a bougé ; rose : les nœuds ancrés";
            case DEFORM_HEAT -> "les arêtes de la grille, du bleu (intact) au rouge (au plafond de déplacement de la région)";
            case STRAIN -> "les arêtes de la grille selon leur allongement, du bleu au rouge (20 % et plus) ; rose :"
                    + " cellules déchirées";
            case IMPACTS -> "rouge : les impacts des 3 dernières secondes, le trait le long de la normale, plus long avec"
                    + " l'énergie (2 blocs à 100 kJ et plus)";
            case PARTS -> "l'emprise de chaque part : vert intacte, vert-jaune éraflée, jaune abîmée, orange critique,"
                    + " rouge détruite, gris détachée";
            case DAMAGE_ZONES -> "une couleur par zone de tête, à son nom";
            case SUBZONES -> "une couleur par zone qui a une parente, à son nom, reliée à elle";
            case CULLING -> "vert : une assembly retenue par le culling ; rouge : écartée — hors du champ, trop"
                    + " loin, ou au-delà du plafond d'instances";
        };
    }

    /** {@return la géométrie du dernier tick, en repère des corps} */
    DebugGeometry geometry() {
        return geometry;
    }

    /** {@return la géométrie des overlays de l'animation à la dernière frame} */
    DebugGeometry animationGeometry() {
        return animation;
    }

    /**
     * {@return vrai si le lecteur natif a été créé : il ne l'est qu'au premier tick d'un overlay
     * allumé — éteints, les overlays ne demandent rien au natif (R-2280, T-551)}
     */
    boolean hasNativeLoader() {
        return loader != null;
    }

    /** Oublie la géométrie et les écarts déjà dits : overlays éteints, ou sortie du monde. */
    void reset() {
        geometry = DebugGeometry.empty();
        animation = DebugGeometry.empty();
        truncationReported = false;
        failureReported = false;
    }

    /**
     * {@return la couleur RGB d'un corps : son genre d'abord, puis son sommeil}
     *
     * @param flags drapeaux {@code BODY_*} de sa plage
     */
    static int colorOf(int flags) {
        if ((flags & DebugGeometry.BODY_STATIC) != 0) {
            return STATIC;
        }
        if ((flags & DebugGeometry.BODY_KINEMATIC) != 0) {
            return KINEMATIC;
        }
        return (flags & DebugGeometry.BODY_SLEEPING) != 0 ? SLEEPING : AWAKE;
    }

    /**
     * Émet des segments en lignes : deux sommets par segment, la direction du segment en
     * normale — c'est d'elle que le shader de lignes tire l'épaisseur à l'écran. Un segment
     * sans longueur n'a pas de direction : il est sauté.
     *
     * @param out tampon de sommets au format des lignes
     * @param position transformation des positions (repère du corps vers la vue)
     * @param normal transformation des directions
     * @param scratch vecteur de travail
     * @param segments {@link DebugGeometry#FLOATS_PER_SEGMENT} flottants par segment
     * @param rgb couleur
     * @return le nombre de segments émis
     */
    static int emit(
            VertexConsumer out,
            Matrix4f position,
            Matrix3f normal,
            Vector3f scratch,
            float[] segments,
            int rgb) {
        float r = ((rgb >> 16) & 0xFF) / 255.0f;
        float g = ((rgb >> 8) & 0xFF) / 255.0f;
        float b = (rgb & 0xFF) / 255.0f;
        int emitted = 0;
        for (int i = 0; i + DebugGeometry.FLOATS_PER_SEGMENT <= segments.length;
                i += DebugGeometry.FLOATS_PER_SEGMENT) {
            float ax = segments[i];
            float ay = segments[i + 1];
            float az = segments[i + 2];
            float bx = segments[i + 3];
            float by = segments[i + 4];
            float bz = segments[i + 5];
            scratch.set(bx - ax, by - ay, bz - az);
            float length = scratch.length();
            if (!(length > MIN_SEGMENT_LENGTH)) {
                continue;
            }
            scratch.div(length).mul(normal);
            out.vertex(position, ax, ay, az)
                    .color(r, g, b, 1.0f)
                    .normal(scratch.x(), scratch.y(), scratch.z())
                    .endVertex();
            out.vertex(position, bx, by, bz)
                    .color(r, g, b, 1.0f)
                    .normal(scratch.x(), scratch.y(), scratch.z())
                    .endVertex();
            emitted++;
        }
        return emitted;
    }

    /** {@return le lecteur de géométrie, créé au premier besoin, ou {@code null} sans natif} */
    private NativeDebugLoader loader(AxionRuntime runtime) {
        if (loader == null && runtime != null) {
            BootstrapOutcome outcome = runtime.outcome();
            if (outcome != null && outcome.isReady()) {
                loader = new NativeDebugLoader(outcome.context());
            }
        }
        return loader;
    }
}
