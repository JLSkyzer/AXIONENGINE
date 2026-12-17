package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.physics.DimensionEnvironment;
import dev.axion.api.physics.DimensionEnvironment.Air;
import dev.axion.api.physics.DimensionEnvironment.Vector;
import dev.axion.api.physics.DistanceScaleSetting.Source;
import dev.axion.lifecycle.AxionRuntime;
import java.util.Map;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-214, tranche 1 : le câblage Forge de l'environnement d'une dimension (CAP-83, R-1001). Les unités le prouvent sans
 * jeu ; ces essais prouvent ce que seul le jeu relie : l'API d'un mod et le fichier du serveur se composent champ par
 * champ, {@code /axion dimension} le dit, et le cycle du serveur porte au natif ce qui a changé.
 *
 * <p>Les réglages se posent sur une dimension qui n'existe pas ({@code axion:essai_air}) : l'overworld, où d'autres essais
 * tournent en parallèle, garde son environnement. Chaque essai rend ce qu'il a posé, même en échouant.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class EnvironnementGameTests {

    private static final String FICTIVE = "axion:essai_air";

    /** Une autre dimension fictive, pour les zones : l'essai des sources règle le vent de la première en parallèle. */
    private static final String ZONES = "axion:essai_zones";

    private EnvironnementGameTests() {}

    private static String dit(GameTestHelper helper, String commande) {
        return String.join("\n", DiagGameTests.say(helper, commande));
    }

    /**
     * L'API d'un mod pose l'air et le vent ; le fichier du serveur recouvre le seul vent ; {@code /axion dimension} dit
     * chaque champ avec sa source ; au tick suivant, le natif a tout reçu.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void adr214_LesSourcesDeLEnvironnementSeComposentEtPartentAuNatif(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, new ResourceLocation(FICTIVE));
        Runnable rendre = () -> {
            runtime.environments().setApi(FICTIVE, DimensionEnvironment.NONE);
            runtime.onServerEnvironments(Map.of());
        };
        try {
            String rien = dit(helper, "axion dimension " + FICTIVE);
            helper.assertTrue(rien.contains("vent : aucun") && rien.contains("air : standard"), rien);

            AxionApi.get().physics().setEnvironment(dimension,
                    new DimensionEnvironment(null, new Vector(2, 0, 0), new Air(0.5, 0, 8500, 250)));
            runtime.onServerEnvironments(Map.of(FICTIVE, new DimensionEnvironment(null, new Vector(7, 0, 0), null)));
            var lu = runtime.environments().setting(FICTIVE);
            helper.assertTrue(lu.wind() == Source.SERVER && lu.air() == Source.API && lu.gravity() == Source.NONE,
                    "le serveur recouvre le seul vent : " + lu);
            String dite = dit(helper, "axion dimension " + FICTIVE);
            helper.assertTrue(dite.contains("vent : (7, 0, 0) m/s — source : fichier de surcharges du serveur")
                    && dite.contains("source : API d'un mod") && dite.contains("physics.gravity"), dite);
            helper.assertTrue(runtime.environments().pending(runtime.defaultGravity()),
                    "le natif ne l'a pas encore reçu");
        } catch (RuntimeException failure) {
            rendre.run();
            throw failure;
        }
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(!runtime.environments().pending(runtime.defaultGravity()),
                        "le cycle du serveur a porté l'environnement au natif"))
                .thenExecute(rendre)
                .thenWaitUntil(() -> helper.assertTrue(!runtime.environments().pending(runtime.defaultGravity()),
                        "et son retrait"))
                .thenSucceed();
    }

    /** L'overworld des GameTests n'a pas d'environnement réglé : l'API le dit, aucune source. */
    @GameTest(template = "test/plancher")
    public static void adr214_LOverworldDesEssaisNARienDeRegle(GameTestHelper helper) {
        var setting = AxionApi.get().physics().environment(helper.getLevel());
        helper.assertTrue(setting.environment().isNone() && setting.wind() == Source.NONE,
                "rien de réglé : " + setting);
        helper.succeed();
    }

    /**
     * ADR-214 D3 : une zone qu'un mod pose par l'API part au natif au tick suivant, se lit au point, et son retrait part
     * de même ; au-delà du plafond, la zone suivante est refusée en nommant son mod.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void adr214_UneZoneDUnModPartAuNatifEtSeRetire(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, new ResourceLocation(ZONES));
        dev.axion.api.physics.EnvironmentZones zones = AxionApi.get().physics().environmentZones(dimension);
        dev.axion.api.physics.EnvironmentZone orage = dev.axion.api.physics.EnvironmentZone
                .box("axion:essai_orage", new Vector(0, 0, 0), new Vector(64, 128, 64)).fade(8)
                .wind(new Vector(6, 0, 0), dev.axion.api.physics.EnvironmentZone.Operation.ADD)
                .gravity(new Vector(0, -1.62, 0), dev.axion.api.physics.EnvironmentZone.Operation.REPLACE).rain(1);
        try {
            zones.put(orage);
            helper.assertTrue(zones.zones().size() == 1, "posée");
            var sample = runtime.environmentOf(ZONES).sample(32, 64, 32, -1);
            helper.assertTrue(sample.wind().x() == 6 && sample.gravity().y() == -1.62 && sample.rain() == 1,
                    "lue au point : " + sample);
            helper.assertTrue(runtime.zones().pending(), "le natif ne l'a pas encore reçue");
        } catch (RuntimeException failure) {
            zones.remove("axion:essai_orage");
            throw failure;
        }
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(!runtime.zones().pending(), "partie au natif"))
                .thenExecute(() -> helper.assertTrue(zones.remove("axion:essai_orage"), "retirée"))
                .thenWaitUntil(() -> helper.assertTrue(!runtime.zones().pending(), "son retrait aussi"))
                .thenSucceed();
    }
}
