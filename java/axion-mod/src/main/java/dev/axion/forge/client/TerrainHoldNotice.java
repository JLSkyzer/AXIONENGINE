package dev.axion.forge.client;

import dev.axion.forge.AxionEntity;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

/**
 * Le message discret au conducteur dont le serveur retient l'engin devant un terrain pas encore prêt (R-649, ADR-240 D10) :
 * dans la barre d'action, tant que {@code hud.terrain_hold_message} le laisse. Un tableau de bord lit {@code vehicle.held}.
 */
final class TerrainHoldNotice {

    private TerrainHoldNotice() {}

    /**
     * Fin d'un tick client.
     *
     * @param player le joueur
     */
    static void tick(LocalPlayer player) {
        if (player.getVehicle() instanceof AxionEntity assembly && assembly.heldByTerrain() && assembly.drivenBy(player)
                && DashboardOverlay.client().getBoolean("hud.terrain_hold_message")) {
            player.displayClientMessage(Component.translatable("axion.trajectory.terrain_not_ready"), true);
        }
    }
}
