package dev.axion.forge.client;

import dev.axion.AxionMod;
import dev.axion.api.input.InputAction;
import dev.axion.api.input.InputFrame;
import dev.axion.camera.AimMarker;
import dev.axion.camera.ViewRig;
import dev.axion.config.AxionConfig;
import dev.axion.definition.SeatAiming;
import dev.axion.definition.SeatMouse;
import dev.axion.definition.Seating;
import dev.axion.forge.AuthoritativeThread;
import dev.axion.forge.AxionEntity;
import dev.axion.input.InputProviders;
import dev.axion.seat.AimDirection;
import dev.axion.seat.AimRegulator;
import dev.axion.seat.HeldMouse;
import dev.axion.seat.SeatPlacement;
import dev.axion.seat.StickCursor;
import dev.axion.seat.VehicleInput;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * La souris qui pilote, chez le client (CAP-122, ADR-230) : le mode que le joueur a choisi au siège, ce qu'elle ajoute à
 * l'entrée du tick, et ce qui s'en dessine. Dans les deux modes elle rend une position de manche, qui entre dans l'entrée
 * comme celle d'un périphérique.
 *
 * <p>Libre, elle tourne une direction fixe dans le monde, que la vue du joueur prend. Dans un cercle, elle déplace un
 * curseur et la vue ne tourne pas. Le regard libre rend la souris à la vue sans toucher ni à l'une ni à l'autre ; un écran
 * ouvert les laisse où elles sont. Thread du client seul.
 */
final class MousePilot {

    /** Le mode choisi, par definition et par siège, le temps de la session, comme la vue. */
    private static final Map<String, SeatMouse.Mode> chosen = new HashMap<>();
    private static final HeldMouse MOUSE = new HeldMouse();
    private static final AimDirection direction = new AimDirection();
    private static final AimRegulator regulator = new AimRegulator();
    private static final StickCursor cursor = new StickCursor();

    private static int vehicle = -1;
    private static int seatRank = -1;
    /** Ce que la souris fait au siège, et le mode choisi ; {@code null} pour un siège qui n'en dit rien. */
    private static SeatMouse seatMouse;
    private static SeatMouse.Mode mode;
    private static double[] lastPosition;
    private static long lastFrame;

    /** Lacet, tangage, roulis de la caméra et champ de vision de la dernière image. */
    private static final double[] camera = new double[4];

    private MousePilot() {}

    /** {@return vrai si la souris du joueur local est libre : le véhicule va où elle montre} */
    static boolean aims() {
        return in(SeatMouse.Mode.AIM);
    }

    private static boolean in(SeatMouse.Mode wanted) {
        LocalPlayer player = Minecraft.getInstance().player;
        return mode == wanted && player != null && player.getVehicle() instanceof AxionEntity assembly
                && assembly.getId() == vehicle && assembly.seatOf(player) == seatRank;
    }

    /** {@return le lacet et le tangage que le joueur vise} */
    static AimDirection direction() {
        return direction;
    }

    /** Le joueur n'est plus assis dans une assembly. */
    static void forget() {
        vehicle = -1;
        seatRank = -1;
        seatMouse = null;
        mode = null;
        MOUSE.forget();
    }

    /**
     * Début de l'envoi d'un tick : le mode du siège, que les appuis du mode de la souris font défiler, et le recentrage du curseur.
     *
     * @param player le joueur
     * @param assembly l'assembly où il est assis
     * @param rank le rang de son siège
     */
    static void tick(LocalPlayer player, AxionEntity assembly, int rank) {
        AuthoritativeThread.requireClient();
        InputFrame commanded = InputProviders.frame();
        int presses = commanded.presses(InputAction.MOUSE_MODE);
        if (commanded.presses(InputAction.MOUSE_CENTER) > 0) {
            cursor.center();
        }
        Seating.Seat seat = assembly.declaredSeat(rank);
        boolean taken = assembly.getId() != vehicle || rank != seatRank;
        vehicle = assembly.getId();
        seatRank = rank;
        SeatMouse.Mode before = taken ? null : mode;
        seatMouse = seat == null ? null : seat.mouse();
        if (seatMouse == null) {
            mode = null;
            return;
        }
        List<SeatMouse.Mode> modes = seatMouse.modes();
        String key = assembly.definitionId() + "#" + rank;
        int at = Math.max(0, modes.indexOf(chosen.get(key)));
        mode = modes.get((at + presses) % modes.size());
        chosen.put(key, mode);
        if (mode != before) {
            engage(assembly);
            if (presses > 0 && modes.size() > 1) {
                player.displayClientMessage(name(mode), true);
            }
        }
    }

    /**
     * {@return le nom d'un mode, pour le joueur}
     *
     * @param mode le mode
     */
    static Component name(SeatMouse.Mode mode) {
        return Component.translatable("axion.seat.mode." + mode.key());
    }

    /** Prendre un mode ne fait rien bouger : la visée part de ce que le véhicule montre déjà, le curseur du centre. */
    private static void engage(AxionEntity assembly) {
        if (mode == SeatMouse.Mode.AIM) {
            double[] forward = forward(assembly, seatMouse.aim(), 1f);
            float[] angles = ViewRig.angles(forward[0], forward[1], forward[2]);
            direction.set(angles[0], angles[1]);
        }
        cursor.center();
        regulator.reset();
        lastPosition = null;
        MOUSE.forget();
        VehicleCamera.restart();
    }

    /** L'avant du node montré, ou du véhicule. */
    private static double[] forward(AxionEntity assembly, SeatAiming aiming, float partialTick) {
        AxionEntity.RenderPose shown = assembly.renderPose(partialTick);
        SeatPlacement.Pose node = aiming.pointer() < 0 ? null : assembly.nodePoseAt(aiming.pointer(), shown);
        float[] rotation = node != null ? node.rotation()
                : new float[] {shown.rotation().x, shown.rotation().y, shown.rotation().z, shown.rotation().w};
        return ViewRig.transform(new double[3], rotation, new float[] {0f, 0f, -1f});
    }

    /**
     * {@return l'entrée du tick, complétée par la souris}
     *
     * @param input l'entrée du clavier et du périphérique
     * @param assembly l'assembly où le joueur est assis
     */
    static VehicleInput complete(VehicleInput input, AxionEntity assembly) {
        if (aims()) {
            AimRegulator.Command command = regulate(assembly);
            return input.withMouse(control -> seatMouse.drives(SeatMouse.Mode.AIM, control), command::value);
        }
        if (in(SeatMouse.Mode.STICK)) {
            AxionConfig config = DashboardOverlay.client();
            StickCursor.Position held = cursor.stick(config.getFloat("input.stick_deadzone"));
            double up = config.getBoolean("input.stick_invert") ? -held.y() : held.y();
            return input.withMouse(control -> seatMouse.drives(SeatMouse.Mode.STICK, control),
                    control -> control == seatMouse.stick().x() ? held.x() : up);
        }
        return input;
    }

    /** Un pas du régulateur, sur la pose que ce client montre. */
    private static AimRegulator.Command regulate(AxionEntity assembly) {
        AxionEntity.RenderPose shown = assembly.renderPose(1f);
        double[] position = {shown.x(), shown.y(), shown.z()};
        double[] velocity = new double[3];
        if (lastPosition != null) {
            for (int axis = 0; axis < 3; axis++) {
                velocity[axis] = (position[axis] - lastPosition[axis]) * 20.0;
            }
        }
        lastPosition = position;
        return regulator.step(seatMouse.aim(), new float[] {shown.rotation().x, shown.rotation().y,
            shown.rotation().z, shown.rotation().w}, direction.vector(), velocity);
    }

    /**
     * Début d'image, avant que les passagers ne soient posés : ce que la souris a tourné la vue va à la visée, ou au
     * curseur, qui le rend à la vue.
     *
     * @param minecraft le client
     */
    static void takeMouse(Minecraft minecraft) {
        AuthoritativeThread.requireClient();
        long now = System.nanoTime();
        double seconds = Math.min(0.1, (now - lastFrame) / 1e9);
        lastFrame = now;
        boolean stick = in(SeatMouse.Mode.STICK);
        if (stick && !minecraft.isPaused()) {
            cursor.relax(seatMouse.stick().returnRate() * seconds);
        }
        if (!stick && !aims() || minecraft.screen != null || InputProviders.frame().freeLook()) {
            return;
        }
        LocalPlayer player = minecraft.player;
        HeldMouse.Turn turn = MOUSE.take(player.getYRot(), player.getXRot());
        if (!stick) {
            direction.turn(turn);
            return;
        }
        player.setYRot(player.getYRot() - turn.yaw());
        player.yRotO -= turn.yaw();
        player.setXRot(player.getXRot() - turn.pitch());
        player.xRotO -= turn.pitch();
        double speed = seatMouse.stick().sensitivity()
                * DashboardOverlay.client().getFloat("input.stick_sensitivity");
        cursor.move(turn.yaw() * speed, -turn.pitch() * speed);
    }

    /**
     * Début d'image, les passagers posés : la vue du joueur est la visée, quoi que le véhicule ait tourné.
     *
     * @param minecraft le client
     */
    static void onFrame(Minecraft minecraft) {
        AuthoritativeThread.requireClient();
        if (!aims() || InputProviders.frame().freeLook()) {
            return;
        }
        LocalPlayer player = minecraft.player;
        // Le corps, lui, reste tourné avec son siège.
        float yaw = player.getYRot() + Mth.wrapDegrees(direction.yaw() - player.getYRot());
        player.setYRot(yaw);
        player.yRotO = yaw;
        player.setYHeadRot(yaw);
        player.yHeadRotO = yaw;
        player.setXRot(direction.pitch());
        player.xRotO = direction.pitch();
    }

    /**
     * Après un tick ou une image : la vue est gardée, pour y lire ce que la souris tournera.
     *
     * @param minecraft le client
     */
    static void keep(Minecraft minecraft) {
        if (aims() || in(SeatMouse.Mode.STICK)) {
            MOUSE.keep(minecraft.player.getYRot(), minecraft.player.getXRot());
        } else {
            MOUSE.forget();
        }
    }

    /** Les angles de la caméra, après tous ceux qui la tournent : les repères s'y projettent. */
    @Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    static final class View {

        private View() {}

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public static void onAngles(ViewportEvent.ComputeCameraAngles event) {
            camera[0] = event.getYaw();
            camera[1] = event.getPitch();
            camera[2] = event.getRoll();
        }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public static void onFov(ViewportEvent.ComputeFov event) {
            if (event.usedConfiguredFov()) {
                camera[3] = event.getFOV();
            }
        }
    }

    /**
     * Ce qui se dessine : souris libre, un cercle où le joueur vise et une croix où le véhicule pointe ; dans un cercle, son
     * bord, sa zone morte, son centre et le curseur. F1 les masque.
     */
    @Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    static final class Reticle {

        private static final int WHITE = 0xE0FFFFFF;
        private static final int FAINT = 0x70FFFFFF;
        private static final int SHADOW = 0x90000000;
        private static final int RADIUS = 7;

        private Reticle() {}

        @SubscribeEvent
        public static void register(RegisterGuiOverlaysEvent event) {
            event.registerBelow(VanillaGuiOverlay.HOTBAR.id(), "mouse_pilot", Reticle::render);
        }

        private static void render(ForgeGui gui, GuiGraphics graphics, float partialTick, int width, int height) {
            Minecraft minecraft = Minecraft.getInstance();
            boolean stick = in(SeatMouse.Mode.STICK);
            if (!stick && !aims() || !seatMouse.reticle() || minecraft.getCameraEntity() != minecraft.player
                    || !(minecraft.player.getVehicle() instanceof AxionEntity assembly)) {
                return;
            }
            if (stick) {
                graphics.drawManaged(() -> stick(graphics, width / 2, height / 2, height));
                return;
            }
            if (camera[3] <= 0) {
                return;
            }
            float[] aimed = at(direction.vector(), width, height);
            float[] pointed = at(forward(assembly, seatMouse.aim(), partialTick), width, height);
            graphics.drawManaged(() -> {
                if (aimed != null) {
                    circle(graphics, Math.round(aimed[0]), Math.round(aimed[1]), RADIUS, WHITE);
                }
                if (pointed != null) {
                    cross(graphics, Math.round(pointed[0]), Math.round(pointed[1]));
                }
            });
        }

        private static void stick(GuiGraphics graphics, int x, int y, int height) {
            AxionConfig config = DashboardOverlay.client();
            double radius = config.getFloat("input.stick_radius") * height;
            double dead = config.getFloat("input.stick_deadzone") * radius;
            circle(graphics, x, y, radius, WHITE);
            if (dead >= 2) {
                circle(graphics, x, y, dead, FAINT);
            }
            graphics.fill(x - 2, y, x + 3, y + 1, FAINT);
            graphics.fill(x, y - 2, x + 1, y + 3, FAINT);
            StickCursor.Position shown = cursor.shown();
            int px = x + (int) Math.round(shown.x() * radius);
            int py = y - (int) Math.round(shown.y() * radius);
            graphics.fill(px - 2, py - 2, px + 3, py + 3, SHADOW);
            graphics.fill(px - 1, py - 1, px + 2, py + 2, WHITE);
        }

        private static float[] at(double[] towards, int width, int height) {
            return AimMarker.project(towards, camera[0], camera[1], camera[2], camera[3], width, height);
        }

        /** Un cercle en points, assez serrés pour se lire à toute taille. */
        private static void circle(GuiGraphics graphics, int x, int y, double radius, int color) {
            int points = (int) Math.max(12, Math.ceil(Math.PI * radius));
            for (int point = 0; point < points; point++) {
                double angle = 2 * Math.PI * point / points;
                int dx = (int) Math.round(radius * Math.cos(angle));
                int dy = (int) Math.round(radius * Math.sin(angle));
                graphics.fill(x + dx, y + dy, x + dx + 2, y + dy + 2, SHADOW);
                graphics.fill(x + dx, y + dy, x + dx + 1, y + dy + 1, color);
            }
        }

        private static void cross(GuiGraphics graphics, int x, int y) {
            graphics.fill(x - 4, y, x + 6, y + 2, SHADOW);
            graphics.fill(x, y - 4, x + 2, y + 6, SHADOW);
            graphics.fill(x - 4, y, x + 5, y + 1, WHITE);
            graphics.fill(x, y - 4, x + 1, y + 5, WHITE);
        }
    }
}
