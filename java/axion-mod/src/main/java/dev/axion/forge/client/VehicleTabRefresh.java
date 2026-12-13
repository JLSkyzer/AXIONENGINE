package dev.axion.forge.client;

import dev.axion.AxionMod;
import dev.axion.content.VehicleCatalog;
import dev.axion.forge.AuthoritativeThread;
import dev.axion.forge.AxionItems;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Tient les onglets créatifs à jour (CAP-111, ADR-206 D4). Minecraft ne les reconstruit que si les fonctions, les droits
 * ou les registres changent ; des definitions rechargées ou reçues d'un serveur n'en font pas partie. Quand la liste des
 * véhicules change, les paramètres mémorisés sont oubliés : la prochaine ouverture, ou l'écran ouvert, reconstruit tous
 * les onglets, ceux des mods qui rangent leurs véhicules compris.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class VehicleTabRefresh {

    private static VehicleCatalog shown = VehicleCatalog.EMPTY;

    private VehicleTabRefresh() {}

    /** Compare la liste des véhicules à celle du tick précédent ; sans rechargement, c'est la même instance. */
    @SubscribeEvent
    public static void watchVehicles(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        VehicleCatalog current = AxionItems.catalog();
        if (!current.equals(shown)) {
            AuthoritativeThread.requireClient();
            shown = current;
            CreativeModeTabs.CACHED_PARAMETERS = null;
        }
    }
}
