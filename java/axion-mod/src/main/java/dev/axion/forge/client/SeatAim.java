package dev.axion.forge.client;

import dev.axion.definition.Seating;
import dev.axion.forge.AuthoritativeThread;
import dev.axion.forge.AxionEntity;
import dev.axion.input.InputProviders;
import dev.axion.seat.Gaze;
import dev.axion.seat.HeldMouse;
import dev.axion.seat.SeatPlacement;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/**
 * Le regard et la souris du joueur assis (client, ADR-208 D4). Forge n'offre aucun événement au mouvement de la
 * souris : {@code MouseHandler.turnPlayer} tourne le joueur entre les ticks et l'image. La vue est donc gardée après
 * chaque tick et après chaque image, et ce qu'elle a tourné lui est rendu au début de l'image suivante, avant que la
 * caméra ne se place : un siège qui suit la souris la tient ainsi, sans Mixin. Le « regard libre » que les mods rapportent
 * (l'entrée {@code freeLook}) la rend.
 *
 * <p>Le regard se lit dans le repère du siège, à la pose que l'image dessine. Thread du client seul.
 */
final class SeatAim {

    private static final HeldMouse MOUSE = new HeldMouse();
    /** Le regard de la dernière image, sans mouvement ; droit devant hors d'un siège qui le demande. */
    private static Gaze look = Gaze.NONE;

    private SeatAim() {}

    /** {@return le siège du joueur local dans une assembly, {@code null} sans} */
    private static Seating.Seat seatOf(LocalPlayer player) {
        return player != null && player.getVehicle() instanceof AxionEntity assembly
                ? assembly.declaredSeat(assembly.seatOf(player))
                : null;
    }

    private static boolean holds(Minecraft minecraft, Seating.Seat seat) {
        return seat != null && seat.followsMouse() && minecraft.screen == null
                && !InputProviders.frame().freeLook();
    }

    /**
     * Début d'image, avant que les passagers ne soient posés et la caméra placée : un siège qui tient la souris rend à
     * la vue ce qu'elle vient de tourner.
     *
     * @param minecraft le client
     */
    static void takeMouse(Minecraft minecraft) {
        AuthoritativeThread.requireClient();
        LocalPlayer player = minecraft.player;
        if (!holds(minecraft, seatOf(player))) {
            return;
        }
        HeldMouse.Turn turn = MOUSE.take(player.getYRot(), player.getXRot());
        player.setYRot(player.getYRot() - turn.yaw());
        player.yRotO -= turn.yaw();
        player.setXRot(player.getXRot() - turn.pitch());
        player.xRotO -= turn.pitch();
    }

    /**
     * Début d'image, les passagers posés : le regard dans le repère du siège, à la pose dessinée.
     *
     * @param minecraft le client
     * @param partialTick fraction du tick de l'image
     */
    static void aim(Minecraft minecraft, float partialTick) {
        LocalPlayer player = minecraft.player;
        Seating.Seat seat = seatOf(player);
        look = Gaze.NONE;
        if (seat != null && seat.look() && player.getVehicle() instanceof AxionEntity assembly) {
            SeatPlacement.Pose pose = assembly.seatPoseAt(assembly.seatOf(player), assembly.renderPose(partialTick));
            if (pose != null) {
                // Souris libre, le regard envoyé est la visée, même quand le regard libre tourne la caméra ailleurs.
                look = MousePilot.aims()
                        ? Gaze.seen(MousePilot.direction().yaw(), MousePilot.direction().pitch(), pose.rotation())
                        : Gaze.seen(player.getYRot(), player.getXRot(), pose.rotation());
            }
        }
    }

    /**
     * Après un tick ou une image : la vue est gardée telle qu'elle est ; hors d'un siège qui suit la souris, le
     * mouvement en attente s'oublie.
     *
     * @param minecraft le client
     */
    static void keep(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        Seating.Seat seat = seatOf(player);
        if (seat == null || !seat.followsMouse()) {
            MOUSE.forget();
            return;
        }
        MOUSE.keep(player.getYRot(), player.getXRot());
    }

    /** {@return le regard et le mouvement de la souris de l'entrée de ce tick, qui sont alors envoyés} */
    static Gaze drain() {
        return MOUSE.drain(look);
    }

    /**
     * {@return le regard que ce client connaît dans une assembly, au format d'une trame de sources : le sien seul, au
     * rang de son siège, {@code NaN} ailleurs ; vide s'il n'y est pas assis à un siège qui le demande}
     *
     * @param assembly l'assembly dessinée
     */
    static float[] gazes(AxionEntity assembly) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null || player.getVehicle() != assembly) {
            return new float[0];
        }
        return gazes(assembly.seatOf(player), assembly.declaredSeat(assembly.seatOf(player)), look);
    }

    /**
     * {@return les regards d'une trame prédite : celui du siège prédit, et pour les autres sièges qui le demandent la
     * dernière lecture reçue du serveur} Sans elle, la prédiction d'une commande qui lit le regard d'un passager le
     * lirait nul dès son deuxième pas.
     *
     * @param seats les sièges de l'assembly
     * @param rank le rang du siège prédit
     * @param own son regard
     * @param received les lectures reçues, par nom de source
     */
    static float[] gazes(List<Seating.Seat> seats, int rank, Gaze own, Map<String, Float> received) {
        if (seats.stream().noneMatch(Seating.Seat::look)) {
            return new float[0];
        }
        float[] gazes = new float[2 * seats.size()];
        java.util.Arrays.fill(gazes, Float.NaN);
        for (int at = 0; at < seats.size(); at++) {
            Seating.Seat seat = seats.get(at);
            if (!seat.look()) {
                continue;
            }
            Float yaw = received.get("seat." + seat.name() + ".look_yaw");
            Float pitch = received.get("seat." + seat.name() + ".look_pitch");
            gazes[2 * at] = at == rank ? own.yawRadians() : yaw != null ? yaw : Float.NaN;
            gazes[2 * at + 1] = at == rank ? own.pitchRadians() : pitch != null ? pitch : Float.NaN;
        }
        return gazes;
    }

    /**
     * {@return les regards d'une trame où seul un siège est connu}
     *
     * @param rank son rang
     * @param seat ce siège, {@code null} sans
     * @param gaze son regard
     */
    static float[] gazes(int rank, Seating.Seat seat, Gaze gaze) {
        if (seat == null || !seat.look() || rank < 0) {
            return new float[0];
        }
        float[] gazes = new float[2 * (rank + 1)];
        java.util.Arrays.fill(gazes, Float.NaN);
        gazes[2 * rank] = gaze.yawRadians();
        gazes[2 * rank + 1] = gaze.pitchRadians();
        return gazes;
    }
}
