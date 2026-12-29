package dev.axion.forge.client;

import dev.axion.AxionMod;
import dev.axion.camera.AttachedLook;
import dev.axion.camera.RolledCamera;
import dev.axion.camera.ViewRig;
import dev.axion.definition.Seating;
import dev.axion.definition.VehicleViews;
import dev.axion.forge.AuthoritativeThread;
import dev.axion.forge.AxionEntity;
import dev.axion.seat.SeatPlacement;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * La caméra de véhicule (ADR-170 D1, D2, D5), chez le client, sans Mixin.
 *
 * <ul>
 *   <li>Assis dans une assembly qui a des vues pour son siège, la touche de perspective de Minecraft (F5) les fait
 *       défiler : ses clics sont consommés au début du tick, avant que Minecraft ne les lise. La perspective suit la
 *       sorte de la vue ; celle d'avant la montée revient à la descente.</li>
 *   <li>À chaque image, {@code ComputeCameraAngles} — que Forge déclenche juste après {@code Camera.setup}, avant le
 *       rendu — pose la caméra de la vue : sa position par {@code Camera.setPosition} (SRG {@code m_90584_}, protégée,
 *       appelée par réflexion), son orientation par l'événement. {@code ComputeFov} donne son champ de vision.</li>
 *   <li>Repli : sans cette méthode, les vues qui se posent ailleurs que l'œil du joueur se dessinent comme la troisième
 *       personne de Minecraft ; le journal le dit une fois.</li>
 *   <li>Un autre mod qui pose la caméra après AXION l'emporte : la vue AXION s'abandonne pour la session, et le journal
 *       le dit une fois (R-1912).</li>
 *   <li>Vue solidaire (ADR-209 D2, {@code attitude: attached}, sauf {@code camera.level_horizon}) : au début de l'image,
 *       le lacet et le tangage du joueur tournent avec son siège, avant la visée ; la caméra n'ajoute que le roulis. Le
 *       regard se tient dans le repère du siège ({@link AttachedLook}).</li>
 *   <li>Toute vue de véhicule : {@code GameRenderer} ne donne à {@code Camera} que son lacet et son tangage, sans refaire
 *       son orientation, et pose le roulis sur la seule matrice de vue. L'orientation de {@code Camera} (noms, particules,
 *       écoute) est donc refaite des trois angles de la vue au premier temps du rendu du monde ({@link RolledCamera},
 *       amendement A275).</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class VehicleCamera {

    private static final Logger LOGGER = LoggerFactory.getLogger(VehicleCamera.class);

    /** {@code Camera.setPosition(double, double, double)}, nom SRG de 1.20.1. */
    private static final String SET_POSITION = "m_90584_";

    /** La vue choisie, par definition et par siège, le temps de la session (D2). */
    private static final Map<String, Integer> chosen = new HashMap<>();
    private static final ViewRig rig = new ViewRig();
    /** Le regard de la vue solidaire, dans le repère du siège. */
    private static final AttachedLook look = new AttachedLook();
    /** Les angles de la vue solidaire à cette image ; {@code null} à l'horizon tenu. */
    private static AttachedLook.Angles tilt;
    /** Lacet, tangage et roulis que la vue a donnés à la caméra à cette image, pas encore rendus à son orientation. */
    private static final float[] viewed = new float[3];
    /** Vrai si {@link #viewed} attend le premier temps du rendu. */
    private static boolean toOrient;
    /** Le réglage du joueur qui tient l'horizon sur toutes les vues. */
    private static boolean levelHorizon;

    private static Method setPosition;
    private static boolean positionUnavailable;
    private static boolean overridden;
    /** La perspective d'avant la montée ; {@code null} hors d'un véhicule à vues. */
    private static CameraType before;
    /** La vue active, et où elle a posé la caméra à cette image ; {@code null} sans. */
    private static VehicleViews.View active;
    private static Vec3 placed;
    private static long lastFrameNanos;
    private static Vec3 lastTarget;
    private static Vec3 velocity = Vec3.ZERO;

    private VehicleCamera() {}

    /** {@return la vue active du joueur local, {@code null} sans} */
    public static VehicleViews.View active() {
        return active;
    }

    /**
     * {@return vrai si la vue active suit le roulis et le tangage, le joueur ne tenant pas l'horizon} En visée à la souris,
     * jamais : la visée est fixe dans le monde (ADR-230 D3).
     */
    static boolean attached() {
        return active != null && active.attitude() == VehicleViews.Attitude.ATTACHED && !levelHorizon && !overridden
                && !MousePilot.aims();
    }

    /** La poursuite repart du cap du véhicule : la visée à la souris vient d'être prise ou rendue. */
    static void restart() {
        rig.reset();
    }

    /** {@return le lacet du regard de la vue solidaire dans le siège, en degrés, positif à droite ; {@code NaN} hors d'elle} */
    static float lookAzimuth() {
        return attached() && look.engaged() ? (float) look.localYaw() : Float.NaN;
    }

    /**
     * Début d'image, avant que la souris ne soit reprise ou les passagers posés : la vue solidaire retrouve le tangage
     * que Minecraft a écrêté.
     *
     * @param minecraft le client
     */
    static void beforeFrame(Minecraft minecraft) {
        AuthoritativeThread.requireClient();
        LocalPlayer player = minecraft.player;
        if (player != null && look.engaged()) {
            float raw = look.rawPitch(player.getXRot(), player.xRotO);
            player.setXRot(raw);
            player.xRotO = raw;
        }
    }

    /**
     * Début d'image, les passagers posés : en vue solidaire, le lacet et le tangage du joueur tournent avec son siège à la
     * pose que l'image dessine, avant la visée et la caméra.
     *
     * @param minecraft le client
     * @param partialTick fraction du tick de l'image
     */
    static void onFrame(Minecraft minecraft, float partialTick) {
        AuthoritativeThread.requireClient();
        tilt = null;
        LocalPlayer player = minecraft.player;
        SeatPlacement.Pose seat = null;
        if (player != null && attached() && minecraft.getCameraEntity() == player
                && player.getVehicle() instanceof AxionEntity assembly) {
            seat = assembly.seatPoseAt(assembly.seatOf(player), assembly.renderPose(partialTick));
        }
        if (seat == null) {
            if (player != null && look.engaged()) {
                player.setXRot(Mth.clamp(player.getXRot(), -90f, 90f));
                player.xRotO = player.getXRot();
            }
            look.forget();
            return;
        }
        boolean cockpit = active.kind() == VehicleViews.Kind.COCKPIT;
        float yaw = player.getYRot();
        tilt = look.follow(yaw, player.getXRot(), seat.rotation(), cockpit ? active.lookYaw() : 180,
                cockpit ? active.lookPitch() : 90);
        SeatedPassengers.turn(player, tilt.yaw() - yaw);
        // La vue d'un joueur assis suit sa tête (LocalPlayer.getViewYRot) : la visée et la caméra la prennent d'ici.
        player.setYHeadRot(tilt.yaw());
        player.yHeadRotO = tilt.yaw();
        player.setXRot(tilt.pitch());
        player.xRotO = tilt.pitch();
    }

    /**
     * Après un tick ou une image : {@code xRotO} à zéro, pour que la souris y laisse son mouvement entier. Rien si la vue a
     * été tournée d'ailleurs depuis l'image.
     *
     * @param minecraft le client
     */
    static void afterFrame(Minecraft minecraft) {
        AuthoritativeThread.requireClient();
        LocalPlayer player = minecraft.player;
        if (player != null && attached() && look.engaged() && player.getXRot() == look.pitch()) {
            player.xRotO = 0f;
        }
    }

    /** Début du tick : F5 fait défiler les vues du siège, et la perspective suit la vue (D2). */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.START) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        levelHorizon = DashboardOverlay.client().getBoolean("camera.level_horizon");
        // La vue d'une autre entité (spectateur, caméra d'un mod ou d'un film) n'est pas celle du conducteur.
        Seat seat = player == null || minecraft.getCameraEntity() != player ? null : seat(player);
        if (seat == null || overridden) {
            leave(minecraft);
            return;
        }
        if (before == null) {
            before = minecraft.options.getCameraType();
            rig.reset();
        }
        String key = seat.assembly().definitionId() + "#" + seat.rank();
        int index = Math.floorMod(chosen.getOrDefault(key, 0), seat.views().size());
        while (minecraft.options.keyTogglePerspective.consumeClick()) {
            index = (index + 1) % seat.views().size();
            rig.reset();
        }
        chosen.put(key, index);
        VehicleViews.View view = seat.views().get(index);
        active = view;
        CameraType wanted = view.kind() == VehicleViews.Kind.COCKPIT ? CameraType.FIRST_PERSON
                : CameraType.THIRD_PERSON_BACK;
        if (minecraft.options.getCameraType() != wanted) {
            minecraft.options.setCameraType(wanted);
        }
    }

    /** Chaque image, après {@code Camera.setup} : la caméra de la vue active (D1, D5). */
    @SubscribeEvent
    public static void onCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        placed = null;
        VehicleViews.View view = active;
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null || event.getCamera().getEntity() != player
                || !(player.getVehicle() instanceof AxionEntity assembly)) {
            return;
        }
        float partialTick = (float) event.getPartialTick();
        AxionEntity.RenderPose shown = assembly.renderPose(partialTick);
        if (view == null) {
            // ADR-177 D1 : sans vue déclarée, le joueur garde son regard ; son œil est celui que son siège règle.
            occupantEye(event, assembly, player, shown);
            return;
        }
        float vehicleYaw = SeatedPassengers.yaw(shown);
        float relativeYaw = Mth.wrapDegrees(player.getViewYRot(partialTick) - vehicleYaw);
        float playerPitch = player.getViewXRot(partialTick);
        long now = System.nanoTime();
        double dt = lastFrameNanos == 0 ? 0 : (now - lastFrameNanos) / 1e6;
        lastFrameNanos = now;
        Vec3 target = new Vec3(shown.x(), shown.y(), shown.z());
        if (lastTarget != null && dt > 0) {
            Vec3 measured = target.subtract(lastTarget).scale(1000.0 / dt);
            velocity = velocity.add(measured.subtract(velocity).scale(Math.min(1, dt / 100.0)));
        }
        lastTarget = target;
        AttachedLook.Angles tilted = tilt;
        switch (view.kind()) {
            case FOLLOW -> {
                if (positionUnavailable) {
                    if (tilted != null) {
                        orient(event, tilted.yaw(), tilted.pitch(), tilted.roll());
                    }
                    return;
                }
                // La poursuite cadre l'emprise de l'ensemble — le véhicule et ce qui lui est attaché (ADR-171 D7,
                // CAP-37) : elle vise le centre de leurs boîtes réunies, décalé depuis la pose dessinée du véhicule,
                // et recule de leur plus grande dimension horizontale.
                AABB box = assembly.getBoundingBox();
                for (AxionEntity member : assembly.clientEnsemble()) {
                    box = box.minmax(member.getBoundingBox());
                }
                Vec3 shift = box.getCenter().subtract(assembly.getBoundingBox().getCenter());
                double size = Math.max(box.getXsize(), box.getZsize());
                if (tilted != null) {
                    // ADR-209 D2 : la poursuite se tient dans le repère du véhicule ; la souris y tourne autour de lui.
                    ViewRig.Tilted held = rig.followAttached(view,
                            new double[] {target.x + shift.x, target.y, target.z + shift.z},
                            rotation(shown.rotation()), size, look.localYaw(), now / 1e6, dt,
                            (from, to) -> free(minecraft, player, from, to));
                    place(event, held.x(), held.y(), held.z(), held.yaw(), held.pitch());
                    event.setRoll(event.getRoll() + held.roll());
                    return;
                }
                if (MousePilot.aims()) {
                    ViewRig.Shot chased = rig.chase(view,
                            new double[] {target.x + shift.x, target.y, target.z + shift.z}, size,
                            player.getViewYRot(partialTick), playerPitch, (from, to) -> free(minecraft, player, from, to));
                    place(event, chased.x(), chased.y(), chased.z(), chased.yaw(), chased.pitch());
                    return;
                }
                ViewRig.Shot shot = rig.follow(view, new double[] {target.x + shift.x, target.y, target.z + shift.z},
                        vehicleYaw,
                        new double[] {velocity.x, velocity.y, velocity.z}, size, relativeYaw, now / 1e6, dt,
                        (from, to) -> free(minecraft, player, from, to));
                place(event, shot.x(), shot.y(), shot.z(), shot.yaw(), shot.pitch());
            }
            case COCKPIT -> {
                int seat = assembly.seatOf(player);
                if (tilted != null) {
                    cockpitAttached(event, assembly, player, view, shown, tilted);
                    return;
                }
                float[] bounded = ViewRig.bounded(vehicleYaw, 0, relativeYaw, playerPitch, view.lookYaw(),
                        view.lookPitch());
                SeatPlacement.Pose pose = view.eye() == null ? null : assembly.seatPoseAt(seat, shown);
                if (pose == null || positionUnavailable) {
                    // L'œil du joueur, celui de Minecraft ou celui que son siège règle : seul le regard se borne.
                    event.setYaw(bounded[0]);
                    event.setPitch(bounded[1]);
                    if (view.eye() == null) {
                        occupantEye(event, assembly, player, shown);
                    }
                    return;
                }
                double[] eye = ViewRig.transform(new double[] {pose.x(), pose.y(), pose.z()}, pose.rotation(),
                        view.eye());
                place(event, eye[0], eye[1], eye[2], bounded[0], bounded[1]);
            }
            case FIXED -> {
                SeatPlacement.Pose pose = assembly.nodePoseAt(view.node(), shown);
                if (pose == null || positionUnavailable) {
                    return;
                }
                if (tilted != null) {
                    // Solidaire : le node, sa tête et son roulis, et le regard du siège dans les bornes de la vue.
                    float[] turned = ViewRig.bounded(0, 0, (float) look.localYaw(), (float) look.localPitch(),
                            view.lookYaw(), view.lookPitch());
                    AttachedLook.Angles fixed = AttachedLook.compose(pose.rotation(), turned[0], turned[1]);
                    place(event, pose.x(), pose.y(), pose.z(), fixed.yaw(), fixed.pitch());
                    event.setRoll(event.getRoll() + fixed.roll());
                    return;
                }
                double[] forward = ViewRig.transform(new double[] {0, 0, 0}, pose.rotation(), new float[] {0, 0, -1});
                float[] base = ViewRig.angles(forward[0], forward[1], forward[2]);
                float[] bounded = ViewRig.bounded(base[0], base[1], Mth.wrapDegrees(player.getViewYRot(partialTick)
                        - vehicleYaw), playerPitch, view.lookYaw(), view.lookPitch());
                place(event, pose.x(), pose.y(), pose.z(), bounded[0], bounded[1]);
            }
        }
    }

    /** Le cockpit solidaire : la vue du joueur, déjà tournée avec le siège, son roulis, et l'œil incliné avec lui. */
    private static void cockpitAttached(ViewportEvent.ComputeCameraAngles event, AxionEntity assembly,
            LocalPlayer player, VehicleViews.View view, AxionEntity.RenderPose shown, AttachedLook.Angles tilted) {
        orient(event, tilted.yaw(), tilted.pitch(), tilted.roll());
        SeatPlacement.Pose pose = assembly.seatPoseAt(assembly.seatOf(player), shown);
        if (pose == null || positionUnavailable || event.getCamera().isDetached()) {
            return;
        }
        Vec3 vanilla = event.getCamera().getPosition();
        double[] eye = view.eye() != null
                ? ViewRig.transform(new double[] {pose.x(), pose.y(), pose.z()}, pose.rotation(), view.eye())
                : ViewRig.attachedEye(assembly.occupantOf(player), pose,
                        new double[] {vanilla.x, vanilla.y, vanilla.z});
        if (position(event.getCamera(), eye[0], eye[1], eye[2])) {
            placed = new Vec3(eye[0], eye[1], eye[2]);
        }
    }

    private static void orient(ViewportEvent.ComputeCameraAngles event, float yaw, float pitch, float roll) {
        event.setYaw(yaw);
        event.setPitch(pitch);
        event.setRoll(event.getRoll() + roll);
    }

    private static float[] rotation(Quaternionf rotation) {
        return new float[] {rotation.x, rotation.y, rotation.z, rotation.w};
    }

    /**
     * L'œil de l'occupant tel que son siège le règle (ADR-177 D1) : celui que le siège déclare, dans son repère ; sinon
     * l'œil de Minecraft, dont l'écart au point du siège est multiplié par l'échelle. Rien ne change sans l'un ni
     * l'autre, ni en troisième personne : la caméra y recule de l'œil que Minecraft a posé.
     */
    private static void occupantEye(ViewportEvent.ComputeCameraAngles event, AxionEntity assembly, LocalPlayer player,
            AxionEntity.RenderPose shown) {
        Seating.Occupant occupant = assembly.occupantOf(player);
        if (positionUnavailable || event.getCamera().isDetached()
                || (occupant.eye() == null && occupant.scale() == 1f)) {
            return;
        }
        SeatPlacement.Pose pose = assembly.seatPoseAt(assembly.seatOf(player), shown);
        if (pose == null) {
            return;
        }
        Vec3 vanilla = event.getCamera().getPosition();
        double[] eye = ViewRig.occupantEye(occupant, pose, new double[] {vanilla.x, vanilla.y, vanilla.z});
        if (position(event.getCamera(), eye[0], eye[1], eye[2])) {
            placed = new Vec3(eye[0], eye[1], eye[2]);
        }
    }

    /**
     * Le premier temps du rendu du monde (le ciel) : le lacet, le tangage et le roulis que la matrice de vue vient de
     * prendre refont l'orientation de la caméra que lisent les noms, les particules et l'écoute (amendement A275). Une
     * fois par image ; l'orientation est refaite par {@code Camera.setup} à la suivante.
     */
    @SubscribeEvent
    public static void onLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_SKY || !toOrient) {
            return;
        }
        Camera camera = event.getCamera();
        RolledCamera.orient(camera.rotation(), camera.getLookVector(), camera.getUpVector(), camera.getLeftVector(),
                viewed[0], viewed[1], viewed[2]);
        toOrient = false;
    }

    /** Après tous les autres : si un mod a déplacé la caméra après AXION, AXION s'efface (R-1912). */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onCameraAnglesLast(ViewportEvent.ComputeCameraAngles event) {
        if (placed != null && event.getCamera().getPosition().distanceToSqr(placed) > 1e-6 && !overridden) {
            overridden = true;
            LOGGER.warn("AXION : un autre mod pose la caméra après AXION ; les vues de véhicule s'effacent pour la"
                    + " session (ADR-170 D5, R-1912)");
        }
        // Les angles de la vue, tels que la matrice de vue les prendra : ceux d'un autre mod avec eux.
        toOrient = active != null && !overridden && event.getCamera().getEntity() == Minecraft.getInstance().player
                && Minecraft.getInstance().player.getVehicle() instanceof AxionEntity;
        if (toOrient) {
            viewed[0] = event.getYaw();
            viewed[1] = event.getPitch();
            viewed[2] = event.getRoll();
        }
    }

    /** Le champ de vision de la vue active, quand elle en déclare un (D1). */
    @SubscribeEvent
    public static void onFov(ViewportEvent.ComputeFov event) {
        VehicleViews.View view = active;
        if (view != null && event.usedConfiguredFov() && !Double.isNaN(view.fov()) && !overridden
                && event.getCamera().getEntity() == Minecraft.getInstance().player) {
            event.setFOV(view.fov());
        }
    }

    private static void place(ViewportEvent.ComputeCameraAngles event, double x, double y, double z, float yaw,
            float pitch) {
        if (!position(event.getCamera(), x, y, z)) {
            return;
        }
        event.setYaw(yaw);
        event.setPitch(pitch);
        placed = new Vec3(x, y, z);
    }

    /** {@return vrai si la caméra a pris la position ; faux au repli, dit une fois} */
    private static boolean position(Camera camera, double x, double y, double z) {
        if (positionUnavailable) {
            return false;
        }
        try {
            if (setPosition == null) {
                setPosition = ObfuscationReflectionHelper.findMethod(Camera.class, SET_POSITION, double.class,
                        double.class, double.class);
            }
            setPosition.invoke(camera, x, y, z);
            return true;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            positionUnavailable = true;
            LOGGER.warn("AXION : la caméra ne se pose pas ({}) ; les vues de véhicule se replient sur la troisième"
                    + " personne de Minecraft (ADR-170 D5)", failure.toString());
            return false;
        }
    }

    /** {@return la part libre d'un segment dans le monde, 1 sans bloc} */
    private static double free(Minecraft minecraft, LocalPlayer player, double[] from, double[] to) {
        Vec3 start = new Vec3(from[0], from[1], from[2]);
        Vec3 end = new Vec3(to[0], to[1], to[2]);
        BlockHitResult hit = minecraft.level.clip(new ClipContext(start, end, ClipContext.Block.VISUAL,
                ClipContext.Fluid.NONE, player));
        if (hit.getType() == HitResult.Type.MISS) {
            return 1;
        }
        double length = start.distanceTo(end);
        return length <= 0 ? 1 : start.distanceTo(hit.getLocation()) / length;
    }

    /** La descente, ou un véhicule sans vue : la perspective d'avant revient. */
    private static void leave(Minecraft minecraft) {
        active = null;
        tilt = null;
        toOrient = false;
        placed = null;
        lastTarget = null;
        lastFrameNanos = 0;
        velocity = Vec3.ZERO;
        if (before != null) {
            minecraft.options.setCameraType(before);
            before = null;
        }
    }

    private record Seat(AxionEntity assembly, int rank, List<VehicleViews.View> views) {}

    private static Seat seat(LocalPlayer player) {
        if (!(player.getVehicle() instanceof AxionEntity assembly)) {
            return null;
        }
        Seating seating = assembly.declaredSeating();
        int rank = assembly.seatOf(player);
        if (seating == null || rank < 0) {
            return null;
        }
        List<VehicleViews.View> views = seating.views().forSeat(rank);
        return views.isEmpty() ? null : new Seat(assembly, rank, views);
    }
}
