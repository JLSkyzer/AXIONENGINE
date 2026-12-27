package dev.axion.forge;

import dev.axion.world.ChunkGrace;
import net.minecraft.Util;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * L'horloge du serveur ne prend pas de retard sur les chunks tant qu'un joueur conduit (R-2412, CAP-107) : la part Forge de
 * {@link ChunkGrace}.
 *
 * <p>Minecraft fixe l'échéance de ses tâches de chunks à la fin de chaque tick, puis vide sa file de tâches, celles du serveur
 * d'abord. La tâche posée ici à la fin du tick passe donc avant tout chunk, et ramène l'échéance à celle de
 * {@link ChunkGrace#deadline}. Sans conducteur, rien n'est posé : l'échéance reste celle de Minecraft.
 *
 * <p>Seul {@code dev.axion.forge} touche Forge et Minecraft (R-401). Sur le thread du serveur seul.
 */
@Mod.EventBusSubscriber(modid = dev.axion.AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class DrivenClock {

    /** Le début du tick en cours, à l'horloge de Minecraft. */
    private static long started;

    private DrivenClock() {}

    /** @param event le début du tick du serveur, avant tout ce que les mods y font */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onTickStart(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            started = Util.getMillis();
        }
    }

    /** @param event la fin du tick du serveur */
    @SubscribeEvent
    public static void onTickEnd(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END && driven(event.getServer())) {
            MinecraftServer server = event.getServer();
            long start = started;
            server.tell(new TickTask(server.getTickCount(), () -> server.delayedTasksMaxNextTickTime =
                    ChunkGrace.deadline(start, Util.getMillis(), server.getNextTickTime())));
        }
    }

    /** {@return vrai si un joueur tient le volant d'une assembly de ce serveur} */
    private static boolean driven(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.getRootVehicle() instanceof AxionEntity assembly && assembly.driverPlayer() != null) {
                return true;
            }
        }
        return false;
    }
}
