package dev.axion.forge.client;

import dev.axion.AxionMod;
import dev.axion.diag.CarryMetrics;
import dev.axion.forge.AssemblyCollision;
import dev.axion.forge.AuthoritativeThread;
import dev.axion.forge.AxionEntities;
import dev.axion.forge.AxionEntity;
import dev.axion.forge.CarrySupports;
import dev.axion.forge.net.AxionNetwork;
import dev.axion.net.CarriedMessage;
import dev.axion.physics.BodyFrame;
import dev.axion.physics.CarriedPlace;
import dev.axion.physics.SurfaceCarry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Le joueur local porté par une assembly (ADR-178 D3, CAP-14), chez le client.
 *
 * <p>Un support (D2) garde la place du joueur dans le repère du corps qui le porte. Trois moments :
 *
 * <ul>
 *   <li><b>au début de son tick</b>, il est reposé à sa place <b>dans le corps à la pose du tick</b> — celle que la collision
 *       balaie —, si bien que son mouvement part du plateau qui a bougé ; puis, sur une face qu'une surface mobile entraîne,
 *       il avance de {@code vitesse × 1/20 s}, arrêté par les blocs et les assemblies (ADR-216 D7) — le serveur juge sa
 *       position avec le même pas ;</li>
 *   <li><b>à la fin du tick</b>, sa place dans le corps se recalcule de là où son mouvement l'a mené, et part au serveur, qui
 *       la montre aux autres joueurs (ADR-185 D1) ; un joueur qui quitte le support en l'air garde la vitesse horizontale
 *       que le plateau et sa surface mobile lui donnaient ;</li>
 *   <li><b>au début de chaque image</b>, il est posé à la pose <b>dessinée</b> à cette image, entre ses deux dernières places,
 *       et tourne avec elle — comme un passager assis (ADR-158 D3) : sans cela, il tremblerait d'un tick de retard sur le
 *       plateau.</li>
 * </ul>
 *
 * <p>Déplacé par autre chose entre deux de ces moments — une téléportation, une correction du serveur —, il perd son support
 * ({@link CarriedPlace#displaced}) : le portage l'y ramènerait. S'il est retombé sur l'assembly, un support neuf y naît.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class CarriedPlayer {

    /** Le support que le dernier tick a trouvé, et ce que le plateau a déplacé le joueur au début du tick. */
    private static CarrySupports.Support carried;
    private static Vec3 carry = Vec3.ZERO;
    /** Le lacet du corps à la dernière image, pour tourner le joueur de ce qu'il a tourné. */
    private static CarrySupports.Support turnedWith;
    private static float lastYaw;
    /** L'assembly qui a porté le joueur local à ce tick, et la pose sur laquelle il a été posé. */
    private static AxionEntity placedOn;
    private static double[] placed;
    /** Où le portage a laissé le joueur, au monde : à la fin de son tick, ou à la dernière image ; {@code null} sans support. */
    private static double[] left;

    private CarriedPlayer() {}

    /** @param event le tick du joueur local */
    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!event.side.isClient() || !(event.player instanceof LocalPlayer player) || player != minecraft.player) {
            return;
        }
        AuthoritativeThread.requireClient();
        long before = System.nanoTime();
        if (event.phase == TickEvent.Phase.START) {
            start(player);
        } else {
            end(player);
        }
        CarryMetrics.GLOBAL.ticked(System.nanoTime() - before);
    }

    /** Un tick du client commence : le joueur local n'y est pas encore posé. */
    static void newTick() {
        placedOn = null;
        placed = null;
    }

    /**
     * {@return la pose de cette assembly sur laquelle le joueur local a été posé à ce tick, {@code null} sinon} Ce
     * qu'elle porte d'autre s'y pose aussi avant que vanilla ne compare les boîtes : posé sur la pose suivante, il
     * aurait un tick de véhicule d'avance et pousserait le joueur à côté duquel il se tient.
     *
     * @param assembly l'assembly porteuse
     */
    static double[] placedPoses(AxionEntity assembly) {
        return assembly == placedOn ? placed : null;
    }

    /** Le portage laisse le joueur là. */
    private static void leave(LocalPlayer player) {
        left = new double[] {player.getX(), player.getY(), player.getZ()};
    }

    /** {@return vrai si le joueur a été déplacé par autre chose que le portage ; son support est alors oublié} */
    private static boolean displaced(LocalPlayer player) {
        if (!CarriedPlace.displaced(left, player.getX(), player.getY(), player.getZ(), AxionEntities.carryTolerance())) {
            return false;
        }
        CarrySupports.forget(player);
        carried = null;
        turnedWith = null;
        left = null;
        return true;
    }

    private static void start(LocalPlayer player) {
        carry = Vec3.ZERO;
        if (displaced(player)) {
            return;
        }
        carried = CarrySupports.of(player);
        if (carried == null || carried.local() == null) {
            return;
        }
        double[] poses = carried.assembly().collisionPoses();
        if (poses == null) {
            return;
        }
        placedOn = carried.assembly();
        placed = poses.clone();
        double[] world = BodyFrame.toWorld(poses, carried.body(), carried.local());
        carry = new Vec3(world[0] - player.getX(), world[1] - player.getY(), world[2] - player.getZ());
        player.setPos(world[0], world[1], world[2]);
        // ADR-216 D7 : le pas de la surface mobile sous lui, arrêté par les blocs et les assemblies.
        SurfaceCarry.Drive drive = carried.assembly().surfaceDrive(poses, carried.body(), carried.collider(),
                carried.normal());
        if (drive.driven()) {
            Vec3 moved = AssemblyCollision.drive(player, drive.perTick());
            carry = carry.add(moved);
            carried.drove(drive, new double[] {moved.x / SurfaceCarry.TICK_SECONDS, moved.y / SurfaceCarry.TICK_SECONDS,
                moved.z / SurfaceCarry.TICK_SECONDS});
        } else {
            carried.drove(drive, new double[3]);
        }
        // Le transport n'est pas un pas : les positions d'avant suivent, et l'animation de marche ne lit que le mouvement
        // propre du joueur.
        player.xo += carry.x;
        player.yo += carry.y;
        player.zo += carry.z;
        player.xOld += carry.x;
        player.yOld += carry.y;
        player.zOld += carry.z;
    }

    private static void end(LocalPlayer player) {
        // ADR-178 D5 : une assembly qui avance dans un joueur le repousse ; le client est maître de sa position.
        Vec3 push = AssemblyCollision.pushOut(player);
        if (push != null) {
            player.setPos(player.getX() + push.x, player.getY() + push.y, player.getZ() + push.z);
        }
        CarrySupports.Support now = CarrySupports.of(player);
        if (now == null) {
            // Un saut ou le bord : il emporte la vitesse que le plateau et sa surface lui donnaient ce tick, à l'horizontale.
            if (carried != null && !player.onGround() && !player.isPassenger()) {
                double[] kept = SurfaceCarry.jumpKeeps(new double[] {carry.x, carry.y, carry.z});
                player.setDeltaMovement(player.getDeltaMovement().add(kept[0], kept[1], kept[2]));
            }
            carried = null;
            left = null;
            return;
        }
        double[] poses = now.assembly().collisionPoses();
        if (poses != null) {
            now.place(BodyFrame.toLocal(poses, now.body(), player.getX(), player.getY(), player.getZ()));
            // Les autres le dessinent là où il se voit : lui seul connaît le véhicule qu'il a dessiné (ADR-185).
            AxionNetwork.sendCarried(player.connection.getConnection(),
                    CarriedMessage.of(now.assembly().getId(), now.body(), now.local()));
        }
        carried = now;
        leave(player);
    }

    /**
     * Pose le joueur à l'image qui commence.
     *
     * @param minecraft le client
     * @param partialTick fraction du tick écoulée
     */
    static void onFrame(Minecraft minecraft, float partialTick) {
        AuthoritativeThread.requireClient();
        LocalPlayer player = minecraft.player;
        CarrySupports.Support support = player == null || minecraft.isPaused() ? null : CarrySupports.of(player);
        if (support == null || support.local() == null || player.isPassenger()) {
            turnedWith = null;
            return;
        }
        if (displaced(player)) {
            return;
        }
        long start = System.nanoTime();
        pose(player, support, partialTick);
        CarryMetrics.GLOBAL.framed(System.nanoTime() - start);
    }

    /** Pose le joueur porté à la pose dessinée de son corps, et le tourne de ce que le corps a tourné. */
    private static void pose(LocalPlayer player, CarrySupports.Support support, float partialTick) {
        AxionEntity assembly = support.assembly();
        double[] poses = assembly.framePoses(assembly.renderPose(partialTick));
        if (poses == null) {
            return;
        }
        double[] before = support.previousLocal();
        double[] after = support.local();
        double[] between = {Mth.lerp(partialTick, before[0], after[0]), Mth.lerp(partialTick, before[1], after[1]),
                Mth.lerp(partialTick, before[2], after[2])};
        double[] world = BodyFrame.toWorld(poses, support.body(), between);
        SeatedPassengers.place(player, world[0], world[1], world[2]);
        leave(player);
        float yaw = BodyFrame.yaw(poses, support.body());
        if (turnedWith == support) {
            SeatedPassengers.turn(player, Mth.wrapDegrees(yaw - lastYaw));
        }
        turnedWith = support;
        lastYaw = yaw;
    }
}
