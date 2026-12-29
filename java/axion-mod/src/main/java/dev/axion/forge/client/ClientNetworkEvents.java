package dev.axion.forge.client;

import dev.axion.AxionMod;
import dev.axion.api.input.InputAction;
import dev.axion.api.input.InputFrame;
import dev.axion.definition.Seating;
import dev.axion.forge.AxionEntity;
import dev.axion.forge.RuntimeAccess;
import dev.axion.forge.net.AxionNetwork;
import dev.axion.input.InputProviders;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.seat.GearSelector;
import dev.axion.seat.VehicleInput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * La connexion du client, vue du client (ADR-150 D5). Classe à part, abonnée pour {@link Dist#CLIENT}
 * seulement : l'événement nomme des classes du client, qu'un serveur dédié n'a pas.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientNetworkEvents {

    /** Le rapport que les appuis de boîte ont choisi (ADR-159 D6) ; le thread du client seul le touche. */
    private static final GearSelector GEAR = new GearSelector();

    private ClientNetworkEvents() {}

    /**
     * Une assembly quitte le monde du client — sa disparition, la fin de son suivi : ce que le récepteur
     * des snapshots gardait d'elle s'oublie, et le serveur la renverra en entier si elle revient.
     */
    @SubscribeEvent
    public static void onEntityLeave(EntityLeaveLevelEvent event) {
        if (!event.getLevel().isClientSide() || !(event.getEntity() instanceof AxionEntity)) {
            return;
        }
        ClientDeformation.forget(event.getEntity().getId());
        ClientPacketListener connection = Minecraft.getInstance().getConnection();
        if (connection != null) {
            AxionNetwork.forgetClientEntity(connection.getConnection(), event.getEntity().getId());
        }
    }

    /**
     * À la déconnexion, les definitions reçues d'un serveur distant s'oublient : le suivant enverra les
     * siennes. L'horloge de rendu aussi : le suivant annoncera son retard d'interpolation.
     */
    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientSnapshots.reset();
        ClientPrediction.reset();
        ClientDeformation.reset();
        AxionRuntime runtime = RuntimeAccess.get();
        if (runtime != null) {
            runtime.onRemoteDisconnect();
            // ADR-207 D5 : l'échelle des distances que le serveur avait dite ne vaut que pour lui.
            runtime.clientDistanceScale().reset();
            runtime.clientEnvironment().reset();
            // ADR-213 D3 : les densités de fluide aussi.
            runtime.clientFluidDensities().replace(dev.axion.api.physics.FluidDensitySetting.Source.SERVER,
                    java.util.Map.of());
        }
    }

    /**
     * Fin d'un tick client : les mods sont questionnés sur ce que le joueur commande (AXION ne fournit aucune touche :
     * {@link InputProviders}), puis un joueur assis à un siège qui déclare des contrôles envoie ses entrées, une fois par
     * tick (R-710, ADR-158 D4), le rapport choisi par les appuis de boîte compris (ADR-159 D6). Rien sinon, ni dans un
     * jeu en pause.
     */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            // Chaque tick, assis ou non : un appui qu'un mod compte ne s'accumule pas hors d'un siège.
            InputProviders.client().poll();
        }
        drive(event);
        if (event.phase == TickEvent.Phase.END) {
            if (!Minecraft.getInstance().isPaused()) {
                StandingBody.tick(Minecraft.getInstance());
            }
            // ADR-208 D4 : la vue que la souris tournera avant la prochaine image.
            SeatAim.keep(Minecraft.getInstance());
            MousePilot.keep(Minecraft.getInstance());
            VehicleCamera.afterFrame(Minecraft.getInstance());
        }
    }

    private static void drive(TickEvent.ClientTickEvent event) {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        ClientPacketListener connection = minecraft.getConnection();
        if (event.phase != TickEvent.Phase.END || player == null || connection == null || minecraft.isPaused()) {
            return;
        }
        ClientPrediction.tick(player);
        ClientDeformation.tick(player, connection.getConnection());
        TerrainHoldNotice.tick(player);
        if (!(player.getVehicle() instanceof AxionEntity assembly)) {
            GEAR.reset();
            SeatCommands.forget();
            MousePilot.forget();
            return;
        }
        int seat = assembly.seatOf(player);
        MousePilot.tick(player, assembly, seat);
        InputFrame commanded = InputProviders.frame();
        byte gear = GEAR.select(assembly.getId(), commanded.presses(InputAction.GEAR_UP),
                commanded.presses(InputAction.GEAR_DOWN), assembly.gearRange());
        if (assembly.seatTakesInput(seat)) {
            // ADR-208 D4 : le regard de la dernière image et le mouvement de la souris depuis l'entrée d'avant.
            VehicleInput keys = VehicleInput.ofKeys(player.input.forwardImpulse, player.input.leftImpulse,
                    player.input.jumping, gear, commanded.held())
                    .withAttitude(commanded.pitch(), commanded.roll(), commanded.yaw());
            Seating.Seat declared = assembly.declaredSeat(seat);
            // ADR-230 : la souris du siège entre ici, avant l'envoi : ce qui part est ce qui se prédit et se rejoue.
            VehicleInput input = MousePilot.complete(AnalogDevice.complete(keys, declared), assembly)
                    .withGaze(SeatAim.drain());
            // ADR-168 D3 : l'entrée partie s'applique aussitôt au véhicule prédit, qui règle aussi leur cadence.
            ClientPrediction.sendInputs(connection.getConnection(), assembly, seat, input);
        }
        SeatCommands.show(player, assembly, seat);
        SeatCommands.showTrim(player, assembly, seat);
    }

    /**
     * Une image commence, avant le rendu du monde : l'horloge de rendu de 21.7 note son heure, à laquelle
     * toutes ses passes se datent, et la pause d'un monde solo, qui suspend aussi son serveur. Puis les
     * passagers des assemblies sont posés à leur siège de cette image, avant que la caméra ne se place. Un siège qui
     * suit la souris la reprend d'abord à la vue, et le regard se lit une fois les passagers posés (ADR-208 D4) et,
     * en vue solidaire, le joueur tourné avec son siège (ADR-209 D2).
     */
    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            Minecraft minecraft = Minecraft.getInstance();
            ClientSnapshots.onFrame(System.nanoTime(), minecraft.isPaused());
            VehicleCamera.beforeFrame(minecraft);
            SeatAim.takeMouse(minecraft);
            MousePilot.takeMouse(minecraft);
            SeatedPassengers.onFrame(minecraft, event.renderTickTime);
            VehicleCamera.onFrame(minecraft, event.renderTickTime);
            MousePilot.onFrame(minecraft);
            SeatAim.aim(minecraft, event.renderTickTime);
            CarriedPlayer.onFrame(minecraft, event.renderTickTime);
            CarriedOthers.onFrame(minecraft, event.renderTickTime);
        } else {
            SeatAim.keep(Minecraft.getInstance());
            MousePilot.keep(Minecraft.getInstance());
            VehicleCamera.afterFrame(Minecraft.getInstance());
        }
    }
}
