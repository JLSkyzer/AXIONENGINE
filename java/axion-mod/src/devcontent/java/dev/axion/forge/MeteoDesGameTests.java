package dev.axion.forge;

import dev.axion.AxionMod;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Le temps qu'il fait pendant un passage des GameTests : clair, sans cycle météo (R-2190, ADR-124 §5).
 *
 * <p>Avec le cycle, la pluie tombait d'elle-même au fil du passage, à un tick qui dépend de la durée des essais qui
 * précèdent : les véhicules des essais lancés tard se mouillaient (ADR-176 D5), adhéraient moins et envoyaient leur
 * mouillé aux joueurs. Ajouter des GameTests ailleurs suffisait à faire tomber un essai sous la pluie. Seuls les essais
 * de la pluie la font tomber, chacun dans son batch, et la rendent claire en finissant.
 *
 * <p>Contenu de développement, jamais empaqueté (R-1790). Sans effet hors du serveur des GameTests.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MeteoDesGameTests {

    private MeteoDesGameTests() {}

    /**
     * Arrête le cycle météo et rend le ciel clair au démarrage du serveur des GameTests.
     *
     * @param event serveur démarré
     */
    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        MinecraftServer serveur = event.getServer();
        if (!(serveur instanceof GameTestServer)) {
            return;
        }
        serveur.getGameRules().getRule(GameRules.RULE_WEATHER_CYCLE).set(false, serveur);
        for (ServerLevel monde : serveur.getAllLevels()) {
            monde.setWeatherParameters(0, 0, false, false);
        }
    }
}
