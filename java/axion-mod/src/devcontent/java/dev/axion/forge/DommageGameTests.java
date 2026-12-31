package dev.axion.forge;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-236 (C-35, R-705, R-1120, R-1121) : le dommage de Minecraft atteint les parts d'une assembly. Une caisse de
 * {@code test/caisse_abimee} porte deux parts de santé faible (2 et 1 point de vie, à 5 000 J le point) : un coup ordinaire de
 * {@code Entity.hurt} les abîme, une explosion aussi, et leurs étapes se lisent sur l'entité.
 *
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class DommageGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    /** Les deux parts de {@code test/caisse_abimee}, dans l'ordre du {@code DEFN} : la caisse, la porte. */
    private static final int PARTS = 2;

    private DommageGameTests() {}

    /** {@return l'étape la plus grave qu'une part de l'assembly ait atteinte} */
    private static int pire(AxionEntity assembly) {
        int pire = 0;
        for (int part = 0; part < PARTS; part++) {
            pire = Math.max(pire, assembly.partStage(part));
        }
        return pire;
    }

    /**
     * R-705 : {@code Entity.hurt} est le point de conversion. Un coup de 30 points, à 200 J le point sans profil, fait 6 000 J,
     * soit 1,2 point de vie de la part touchée : elle sort d'intacte, et le serveur le sait avant la fin du tick suivant.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void unCoupDeMinecraftAbimeUnePart(GameTestHelper helper) {
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/caisse_abimee", new Vec3(4.5, DESSUS_DALLE, 4.5), IDENTITE);
        boolean[] fait = {false};
        helper.succeedWhen(() -> {
            helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée");
            if (!fait[0]) {
                helper.assertTrue(pire(assembly) == 0, "intacte avant le coup");
                fait[0] = true;
                helper.assertTrue(assembly.hurt(helper.getLevel().damageSources().generic(), 30f),
                        "le coup est retenu (R-705)");
                throw new net.minecraft.gametest.framework.GameTestAssertException("en attente du tick de dommage");
            }
            helper.assertTrue(pire(assembly) >= 1, "une part est sortie d'intacte : étape " + pire(assembly));
        });
    }

    /**
     * T-1633 (R-1440, A418) : une animation dont le déclencheur est {@code stage:<part>:<étape>} se joue quand la part entre
     * dans l'étape, même franchie d'un coup ; celle d'une étape que la part n'a pas atteinte ne se joue pas.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void t1633_UneEtapeDeDommageJoueSonAnimation(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/anime/glissiere_abimee", new Vec3(4.5, DESSUS_DALLE, 4.5), IDENTITE);
        boolean[] fait = {false};
        helper.succeedWhen(() -> {
            helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée");
            if (!fait[0]) {
                helper.assertTrue(assembly.partStage(0) == 0 && !assembly.animation().state().layer(1).playing(),
                        "intacte, elle ne joue rien");
                fait[0] = true;
                helper.assertTrue(assembly.hurt(helper.getLevel().damageSources().generic(), 30f), "le coup est retenu");
                throw new net.minecraft.gametest.framework.GameTestAssertException("en attente du tick de dommage");
            }
            int etape = assembly.partStage(0);
            helper.assertTrue(etape >= 1 && etape < dev.axion.definition.Damage.DESTROYED, "abîmée, pas détruite : " + etape);
            helper.assertTrue(assembly.animation().state().layer(1).playing(), "stage:corps:SCRATCHED joue la couche 1");
            helper.assertTrue(!assembly.animation().state().layer(2).playing(), "stage:corps:DESTROYED ne joue rien");
        });
    }

    /**
     * T-1767 (R-810, R-1762) : {@code /axion damage <cible> hit <énergie>}, tapée à la console, frappe l'assembly. Elle n'avait
     * jamais marché : l'impact qu'elle construisait ne disait ni son aire, ni sa masse, ni son origine, et il était refusé.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void t1767_LaCommandeDeDegatsFrappeUnePart(GameTestHelper helper) {
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/caisse_abimee", new Vec3(4.5, DESSUS_DALLE, 4.5), IDENTITE);
        int[] rendu = {-1};
        helper.succeedWhen(() -> {
            helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée");
            if (rendu[0] < 0) {
                helper.assertTrue(pire(assembly) == 0, "intacte avant le coup");
                net.minecraft.server.MinecraftServer serveur = helper.getLevel().getServer();
                rendu[0] = serveur.getCommands().performPrefixedCommand(
                        serveur.createCommandSourceStack(), "axion damage " + assembly.getUUID() + " hit 6000");
                throw new net.minecraft.gametest.framework.GameTestAssertException("en attente du tick de dommage");
            }
            helper.assertTrue(rendu[0] == 1, "la commande a échoué : " + rendu[0]);
            helper.assertTrue(pire(assembly) >= 1, "une part est sortie d'intacte : étape " + pire(assembly));
        });
    }

    /**
     * R-1121 : un type de dégâts que rien ne décrit n'est pas ignoré, il devient un impact contondant au centre ; un coup
     * de 0 point ne fait rien (R-705).
     */
    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void unCoupSansDegatNeFaitRien(GameTestHelper helper) {
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/caisse_abimee", new Vec3(4.5, DESSUS_DALLE, 4.5), IDENTITE);
        helper.runAfterDelay(40, () -> {
            helper.assertTrue(!assembly.hurt(helper.getLevel().damageSources().generic(), 0f),
                    "zéro point : rien à retenir");
            helper.assertTrue(pire(assembly) == 0, "toujours intacte");
            helper.succeed();
        });
    }

    /**
     * 13.2 : une explosion de rayon 3 à deux blocs de la caisse lui fait des dégâts de Minecraft par {@code hurt} ; le natif
     * les répartit sur les pièces qu'elle touche, comme un coup, et l'assembly sort d'intacte. La {@code DamageSource} d'une
     * explosion sans entité source n'a pas de position : le centre vient de {@code ExplosionEvent.Detonate}.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void uneExplosionAbimeLAssembly(GameTestHelper helper) {
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/caisse_abimee", new Vec3(4.5, DESSUS_DALLE, 4.5), IDENTITE);
        boolean[] fait = {false};
        helper.succeedWhen(() -> {
            helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée");
            if (!fait[0]) {
                fait[0] = true;
                Vec3 centre = helper.absoluteVec(new Vec3(4.5, DESSUS_DALLE + 0.5, 6.5));
                helper.getLevel().explode(null, centre.x, centre.y, centre.z, 3f, Level.ExplosionInteraction.NONE);
                throw new net.minecraft.gametest.framework.GameTestAssertException("en attente du tick de dommage");
            }
            helper.assertTrue(pire(assembly) >= 1, "l'explosion a abîmé une part : étape " + pire(assembly));
        });
    }
}
