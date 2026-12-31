package dev.axion.forge;

import dev.axion.api.attach.AttachResult;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * Deux chemins du dommage de bout en bout, sur le serveur et la vraie physique : la part d'un choc qu'une attache laisse passer
 * (T-895, ADR-243 D11) et la chaleur d'un feu de Minecraft (T-847, R-1181).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class TransfertEtFeuGameTests {

    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    /** Les parts de {@code test/remorque} : châssis, carrosserie, capot. */
    private static final int PARTS = 3;

    private TransfertEtFeuGameTests() {}

    /** {@return la santé des parts, sommée, chacune de 0 à 1} */
    private static float sante(AxionEntity assembly) {
        float somme = 0f;
        for (int part = 0; part < PARTS; part++) {
            somme += assembly.partHealthOf(part);
        }
        return somme;
    }

    private static void frapper(AxionEntity assembly, float energie) {
        assembly.queueHit(new DamageIntake.Hit(false,
                new double[] {assembly.getX(), assembly.getY() + 1.0, assembly.getZ()}, new float[] {0f, 1f, 0f},
                energie, 0f, dev.axion.physics.SimCommandStream.NO_SOURCE, 4 /* api */, 2 /* BLUNT */, 0, "axion:api"));
    }

    private static AxionEntity buggy(GameTestHelper helper, String definition, double x, double z) {
        return AssembliesDeTest.poser(helper, definition, new Vec3(x, DESSUS_DALLE + 0.3, z), DROIT);
    }

    private static void atteler(GameTestHelper helper, AxionEntity devant, AxionEntity derriere) {
        AttachResult resultat = ForgeAxionApi.view(devant).attachments()
                .attach("attelage", ForgeAxionApi.view(derriere), "attelage", "rope");
        helper.assertTrue(resultat.status() == AttachResult.Status.ATTACHED, "attelée : " + resultat.message());
    }

    /**
     * T-895 : une voiture attelée reçoit un choc, la remorque en prend sa part par l'attache, dont le socket déclare
     * {@code transfer.damage} ; la même attache sans transfert ne laisse rien passer.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300)
    public static void t895_LaRemorquePrendSaPartDuChoc(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity voiture = buggy(helper, "axion:test/remorque_transfert", 4.0, 5.0);
        AxionEntity remorque = buggy(helper, "axion:test/remorque", 4.0, 10.0);
        AxionEntity temoinDevant = buggy(helper, "axion:test/remorque", 11.0, 5.0);
        AxionEntity temoin = buggy(helper, "axion:test/remorque", 11.0, 10.0);
        float[] avant = new float[2];
        helper.startSequence()
                .thenIdle(30)
                .thenExecute(() -> {
                    atteler(helper, voiture, remorque);
                    atteler(helper, temoinDevant, temoin);
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    avant[0] = sante(remorque);
                    avant[1] = sante(temoin);
                    frapper(voiture, 2.0e6f);
                    frapper(temoinDevant, 2.0e6f);
                })
                .thenWaitUntil(() -> helper.assertTrue(sante(voiture) < PARTS && sante(temoinDevant) < PARTS,
                        "les deux voitures encaissent : " + sante(voiture) + ", " + sante(temoinDevant)))
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(sante(remorque) < avant[0],
                            "la remorque prend sa part par l'attache : santé " + sante(remorque) + ", avant " + avant[0]);
                    helper.assertTrue(sante(temoin) == avant[1],
                            "sans transfer.damage rien ne passe : santé " + sante(temoin) + ", avant " + avant[1]);
                })
                .thenSucceed();
    }

    /**
     * T-847 : un feu de Minecraft, sur de la netherrack dans le volume de la caisse, l'échauffe jusqu'à lui faire perdre de la
     * santé ; la porte, à deux blocs, et une seconde caisse hors du feu restent intactes.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void t847_UnFeuDeMinecraftAbimeCeQuIlChauffe(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity chauffee = AssembliesDeTest.poser(helper, "axion:test/caisse_abimee",
                new Vec3(4.5, DESSUS_DALLE, 4.5), DROIT);
        AxionEntity loin = AssembliesDeTest.poser(helper, "axion:test/caisse_abimee",
                new Vec3(12.5, DESSUS_DALLE, 12.5), DROIT);
        BlockPos foyer = new BlockPos(4, (int) DESSUS_DALLE - 1, 4);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(chauffee.hasPhysicalBounds() && loin.hasPhysicalBounds(),
                        "les assemblies sont simulées"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(chauffee.partHealthOf(0) == 1f && chauffee.partHealthOf(1) == 1f, "intactes");
                    helper.setBlock(foyer, Blocks.NETHERRACK);
                    helper.setBlock(foyer.above(), Blocks.FIRE);
                })
                .thenWaitUntil(() -> helper.assertTrue(chauffee.partHealthOf(0) < 1f,
                        "la caisse au-dessus du feu perd de la santé : " + chauffee.partHealthOf(0) + ", boîte "
                                + chauffee.getBoundingBox() + ", feu à " + helper.absolutePos(foyer.above())
                                + ", état " + helper.getBlockState(foyer.above())))
                .thenExecute(() -> {
                    helper.setBlock(foyer.above(), Blocks.AIR);
                    helper.assertTrue(chauffee.partHealthOf(1) == 1f,
                            "la porte, hors du feu, reste intacte : " + chauffee.partHealthOf(1));
                    helper.assertTrue(loin.partHealthOf(0) == 1f && loin.partHealthOf(1) == 1f,
                            "la caisse hors du feu reste intacte");
                })
                .thenSucceed();
    }
}
