package dev.axion.forge.client;

import dev.axion.forge.AuthoritativeThread;
import dev.axion.forge.AxionEntity;
import dev.axion.seat.SeatPlacement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import org.joml.Quaternionf;

/**
 * Les passagers des assemblies, posés à chaque image (client ; ADR-158 D3, précisé par ADR-159).
 *
 * <p>Une assembly est dessinée à la pose de l'interpolation datée de l'image ; Minecraft, lui, dessine une
 * entité entre ses deux derniers ticks. Posé au seul tick, un passager — et la caméra du joueur assis — aurait un
 * tick de retard sur son siège : 75 cm à 15 m/s. Au début de chaque image, après les ticks et avant la caméra et
 * le rendu, chaque passager est donc posé au siège de la pose dessinée, ses positions ancienne et courante
 * confondues : quel que soit le {@code partialTick}, l'image le montre assis à sa place. Le tick suivant le repose
 * comme avant, et rien de ce qui part au serveur ne vient d'ici.
 *
 * <p>Le joueur local tourne aussi avec son siège, d'image en image, comme le fait {@code Entity.turn} avec la
 * souris : son regard, sa tête et son corps gardent leur angle par rapport au lacet du siège
 * ({@link SeatPlacement#yaw}), celui dont le serveur tourne un mob assis et dont {@code OccupantRender} penche son
 * dessin (ADR-209 D3) : au-delà de la verticale, le corps reste assis. En vue solidaire (ADR-209 D2),
 * {@link VehicleCamera} le tourne avec la rotation entière de son siège, à sa place. Les autres joueurs
 * tournent chez eux et arrivent tournés ; les tourner ici les tournerait deux fois.
 */
final class SeatedPassengers {

    /** L'assembly où le joueur local est assis, {@code -1} sans. */
    private static int vehicle = -1;
    /** Son siège. */
    private static int seatRank = -1;
    /** Le lacet de ce siège à l'image précédente, en degrés. */
    private static float lastYaw;

    private SeatedPassengers() {}

    /**
     * Pose les passagers à l'image qui commence.
     *
     * @param minecraft le client
     * @param partialTick fraction du tick écoulée, celle avec laquelle l'image sera dessinée
     */
    static void onFrame(Minecraft minecraft, float partialTick) {
        AuthoritativeThread.requireClient();
        ClientLevel level = minecraft.level;
        if (level == null) {
            vehicle = -1;
            return;
        }
        LocalPlayer player = minecraft.player;
        boolean seated = false;
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof AxionEntity assembly) || !assembly.isVehicle() || !assembly.interpolating()) {
                continue;
            }
            AxionEntity.RenderPose shown = assembly.renderPose(partialTick);
            for (Entity passenger : assembly.getPassengers()) {
                SeatPlacement.Pose seat = assembly.seatPoseAt(assembly.seatOf(passenger), shown);
                if (seat != null) {
                    place(passenger, seat.x(), seat.y() + assembly.riderOffset(passenger), seat.z());
                }
            }
            if (player != null && player.getVehicle() == assembly) {
                int rank = assembly.seatOf(player);
                SeatPlacement.Pose own = assembly.seatPoseAt(rank, shown);
                if (own != null) {
                    seated = true;
                    turnWith(player, assembly.getId(), rank, SeatPlacement.yaw(own.rotation()));
                }
            }
        }
        if (!seated) {
            vehicle = -1;
        }
    }

    /** Pose une entité à sa place dessinée, positions ancienne et courante confondues : quel que soit le partialTick, elle y est. */
    static void place(Entity passenger, double x, double y, double z) {
        passenger.setPos(x, y, z);
        passenger.xo = x;
        passenger.yo = y;
        passenger.zo = z;
        passenger.xOld = x;
        passenger.yOld = y;
        passenger.zOld = z;
    }

    /** Tourne le joueur de ce que son siège a tourné depuis l'image d'avant ; rien à la première ni à un autre siège. */
    private static void turnWith(LocalPlayer player, int id, int rank, float yaw) {
        if (vehicle != id || seatRank != rank) {
            vehicle = id;
            seatRank = rank;
            lastYaw = yaw;
            return;
        }
        float delta = Mth.wrapDegrees(yaw - lastYaw);
        lastYaw = yaw;
        if (!VehicleCamera.attached()) {
            turn(player, delta);
        }
    }

    /**
     * {@return l'écart du corps du joueur local au lacet dont son siège l'a tourné à la dernière image, en degrés, positif à
     * droite ; {@code NaN} si ce n'est pas ce siège}
     *
     * @param player le joueur local
     * @param id identifiant réseau de l'assembly
     * @param rank rang du siège
     */
    static float bodyAzimuth(LocalPlayer player, int id, int rank) {
        return vehicle == id && seatRank == rank ? Mth.wrapDegrees(player.yBodyRot - lastYaw) : Float.NaN;
    }

    /** Tourne le joueur, sa tête et son corps, de {@code delta} degrés, comme le fait la souris. */
    static void turn(LocalPlayer player, float delta) {
        if (delta == 0f) {
            return;
        }
        player.setYRot(player.getYRot() + delta);
        player.yRotO += delta;
        player.setYHeadRot(player.getYHeadRot() + delta);
        player.yHeadRotO += delta;
        player.yBodyRot += delta;
        player.yBodyRotO += delta;
    }

    /** {@return le lacet de Minecraft, en degrés, de l'avant de la pose (son {@code -Z}, §6.5)} */
    static float yaw(AxionEntity.RenderPose shown) {
        return yaw(shown.rotation());
    }

    /**
     * {@return le lacet de Minecraft, en degrés, de l'avant d'une orientation} À la verticale l'avant n'a plus de cap : il
     * se lit sur le haut, comme celui d'un siège ({@link SeatPlacement#yaw}, amendement A275) — le bruit d'un flottant ne
     * le jette plus d'un demi-tour au passage d'un pôle.
     */
    static float yaw(Quaternionf rotation) {
        return SeatPlacement.yaw(new float[] {rotation.x, rotation.y, rotation.z, rotation.w});
    }
}
