package dev.axion.forge.client;

import dev.axion.definition.Seating;
import dev.axion.forge.AuthoritativeThread;
import dev.axion.forge.AxionEntity;
import dev.axion.forge.net.AxionNetwork;
import dev.axion.net.AzimuthMessage;
import dev.axion.seat.StandingAzimuth;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/**
 * Le corps du joueur local debout sur un siège, tourné dans le repère de ce siège (ADR-209, tranche 7) : l'azimut que ce
 * client envoie au serveur, et que les autres dessinent.
 *
 * <p>À l'horizon tenu, son corps tourne avec le lacet du siège ({@link SeatedPassengers}) : l'azimut est leur écart. En vue
 * solidaire, le lacet monde de son regard et celui du siège ne passent pas les pôles d'une boucle à la même image, et le
 * corps que Minecraft tient à moins de 50° du premier s'écarterait du second d'un demi-tour ; l'azimut suit alors le regard
 * dans le siège, par la même règle ({@link StandingAzimuth#follow}), et ce client se dessine avec lui.
 */
final class StandingBody {

    /** Un azimut inchangé se redit après tant de ticks : une trame que le serveur a écartée ne reste pas perdue. */
    private static final int REPEAT_TICKS = 20;

    /** L'assembly et le siège où il est debout, {@code -1} sans. */
    private static int vehicle = -1;
    private static int seat = -1;
    /** Son azimut au tick d'avant et à ce tick, en degrés. */
    private static float before;
    private static float now;
    /** Vrai si l'azimut suit le regard d'une vue solidaire. */
    private static boolean attached;
    private static int sentSteps;
    private static int sinceSent;

    private StandingBody() {}

    /**
     * Fin d'un tick : l'azimut avance, et part s'il a changé.
     *
     * @param minecraft le client
     */
    static void tick(Minecraft minecraft) {
        AuthoritativeThread.requireClient();
        LocalPlayer player = minecraft.player;
        if (player == null || !(player.getVehicle() instanceof AxionEntity assembly)
                || assembly.occupantOf(player).pose() != Seating.Pose.STAND) {
            vehicle = -1;
            return;
        }
        int rank = assembly.seatOf(player);
        float own = SeatedPassengers.bodyAzimuth(player, assembly.getId(), rank);
        if (rank < 0 || Float.isNaN(own)) {
            vehicle = -1;
            return;
        }
        boolean fresh = vehicle != assembly.getId() || seat != rank;
        float look = VehicleCamera.lookAzimuth();
        attached = !Float.isNaN(look);
        before = fresh ? own : now;
        now = attached ? StandingAzimuth.follow(before, look, player.attackAnim > 0f) : own;
        vehicle = assembly.getId();
        seat = rank;
        int steps = StandingAzimuth.steps(now);
        if (fresh || steps != sentSteps || ++sinceSent >= REPEAT_TICKS) {
            sentSteps = steps;
            sinceSent = 0;
            AxionNetwork.sendAzimuth(player.connection.getConnection(), AzimuthMessage.of(vehicle, rank, now));
        }
    }

    /**
     * {@return l'azimut dont le joueur local se dessine dans ce siège, en degrés, {@code NaN} : celui de son lacet monde,
     * qui tourne avec le siège}
     *
     * @param assembly l'assembly
     * @param rank rang du siège
     * @param partialTick fraction du tick de l'image
     */
    static float drawn(AxionEntity assembly, int rank, float partialTick) {
        return attached && vehicle == assembly.getId() && seat == rank
                ? StandingAzimuth.between(before, now, partialTick) : Float.NaN;
    }
}
