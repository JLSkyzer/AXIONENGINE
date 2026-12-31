package dev.axion.forge;

import dev.axion.AxionMod;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * Le monde d'un passage des GameTests : temps clair, sans cycle météo, et sans créature qui apparaisse d'elle-même (R-2190,
 * ADR-124 §5). {@link GameTestServer} écrit ces deux règles pour son monde ; elles n'y sont pas une fois le serveur démarré.
 *
 * <p>Avec le cycle, la pluie tombait d'elle-même au fil du passage, à un tick qui dépend de la durée des essais qui
 * précèdent : les véhicules des essais lancés tard se mouillaient (ADR-176 D5), adhéraient moins et envoyaient leur
 * mouillé aux joueurs. Ajouter des GameTests ailleurs suffisait à faire tomber un essai sous la pluie. Seuls les essais
 * de la pluie la font tomber, chacun dans son batch, et la rendent claire en finissant.
 *
 * <p>Avec les créatures, Minecraft cherche toutes les 1200 ticks où faire apparaître un chat près d'un joueur, et lit un bloc
 * de chunks qu'un billet demande sans qu'ils soient prêts : le serveur attend qu'ils soient générés. Un essai qui tient les fils
 * de la génération ({@code FilsOccupes}) l'arrêtait alors deux minutes, si ce tick tombait pendant qu'il les tenait (T-1199 et
 * T-1198 à la CI, le 2026-12-31).
 *
 * <p>Contenu de développement, jamais empaqueté (R-1790). Sans effet hors du serveur des GameTests.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class MondeDesGameTests {

    private MondeDesGameTests() {}

    /**
     * Pose les règles du monde d'essai et rend le ciel clair au démarrage du serveur des GameTests.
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
        serveur.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(false, serveur);
        for (ServerLevel monde : serveur.getAllLevels()) {
            monde.setWeatherParameters(0, 0, false, false);
        }
    }

    /** Rien n'arrive dans ce monde qu'un essai n'ait demandé : ni pluie, ni créature. */
    @GameTest(template = "test/plancher", timeoutTicks = 20)
    public static void leMondeDesEssaisNeChangePasDeLuiMeme(GameTestHelper helper) {
        GameRules regles = helper.getLevel().getGameRules();
        helper.assertTrue(!regles.getBoolean(GameRules.RULE_WEATHER_CYCLE), "le cycle météo tourne");
        helper.assertTrue(!regles.getBoolean(GameRules.RULE_DOMOBSPAWNING), "des créatures apparaissent d'elles-mêmes");
        helper.succeed();
    }
}
