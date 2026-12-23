package dev.axion.forge.client;

import dev.axion.AxionMod;
import dev.axion.forge.AxionEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Le clic d'un joueur assis sur un bouton de son propre véhicule (ADR-218, {@code seats[].buttons}). Minecraft ne vise pas
 * l'entité chevauchée dont l'œil du joueur sort : quand le regard rencontre un bouton du siège avant ce que le jeu vise, la
 * touche d'utilisation part vers le véhicule, par le message d'interaction de Minecraft. Tout autre clic reste au jeu.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class SeatButtonClick {

    private SeatButtonClick() {}

    /** @param event la touche d'utilisation, avant que le jeu n'en fasse quelque chose */
    @SubscribeEvent
    public static void onUseKey(InputEvent.InteractionKeyMappingTriggered event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!event.isUseItem() || event.getHand() != InteractionHand.MAIN_HAND || minecraft.player == null
                || minecraft.gameMode == null || !(minecraft.player.getVehicle() instanceof AxionEntity vehicle)) {
            return;
        }
        double distance = vehicle.aimedSeatButton(minecraft.player);
        HitResult aimed = minecraft.hitResult;
        boolean itself = aimed instanceof EntityHitResult entity && entity.getEntity() == vehicle;
        if (distance < 0.0 || !itself && aimed != null && aimed.getType() != HitResult.Type.MISS
                && aimed.getLocation().distanceTo(minecraft.player.getEyePosition()) < distance) {
            return;
        }
        minecraft.gameMode.interact(minecraft.player, vehicle, InteractionHand.MAIN_HAND);
        event.setSwingHand(true);
        event.setCanceled(true);
    }
}
