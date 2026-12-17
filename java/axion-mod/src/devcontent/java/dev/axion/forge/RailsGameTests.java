package dev.axion.forge;

import dev.axion.api.vehicle.Rail;
import dev.axion.physics.BogieReport;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * Les véhicules sur rails en jeu (ADR-218, tranche 2 ; T-398) : des rails de Minecraft posés dans le monde deviennent une
 * voie au natif, le wagonnet de test ({@code axion:test/rails/wagonnet}, un bogie porté à deux essieux) s'y tient, les
 * rails motorisés alimentés le poussent, et l'API le fait dérailler puis le repose.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class RailsGameTests {

    private static final String WAGONNET = "axion:test/rails/wagonnet";

    /** Le dessus de la dalle du gabarit {@code plancher_16}, en coordonnées du test : les rails y sont posés. */
    private static final int RAILS_Y = 2;

    /** La ligne des rails, en x ; ils vont de z = 1 à z = 14. */
    private static final int LIGNE_X = 8;

    /** Un demi-tour autour de y : l'avant du modèle (−Z) regarde vers +Z, le sens où la ligne se parcourt. */
    private static final float[] VERS_LE_SUD = {0f, 1f, 0f, 0f};

    private RailsGameTests() {}

    /** Une ligne de rails nord-sud ; motorisée, sur des blocs de redstone qui l'alimentent. */
    private static void poserLaLigne(GameTestHelper helper, boolean motorisee) {
        for (int z = 1; z <= 14; z++) {
            if (motorisee) {
                helper.setBlock(new BlockPos(LIGNE_X, RAILS_Y - 1, z), Blocks.REDSTONE_BLOCK);
                helper.setBlock(new BlockPos(LIGNE_X, RAILS_Y, z), Blocks.POWERED_RAIL);
            } else {
                helper.setBlock(new BlockPos(LIGNE_X, RAILS_Y, z), Blocks.RAIL);
            }
        }
    }

    /** Le wagonnet, son nœud à sa hauteur au-dessus du rail, au milieu de la ligne en x, à {@code z}. */
    private static AxionEntity poser(GameTestHelper helper, double z) {
        Vec3 ici = new Vec3(LIGNE_X + 0.5, RAILS_Y + 1.0 / 16.0 + 0.1, z);
        ObservateursDeTest.declarer(helper, ici);
        return AssembliesDeTest.poser(helper, WAGONNET, ici, VERS_LE_SUD);
    }

    /** Attend que le wagonnet soit créé et que son bogie ait trouvé la voie : la création attend ses tuiles. */
    private static void surLaVoie(GameTestHelper helper, AxionEntity wagon) {
        List<BogieReport> rapports = wagon.bogieReports();
        helper.assertTrue(!rapports.isEmpty() && rapports.get(0) != null && rapports.get(0).onTrack(),
                "le bogie n'a pas encore trouvé la voie");
    }

    private static BogieReport bogie(GameTestHelper helper, AxionEntity wagon) {
        List<BogieReport> rapports = wagon.bogieReports();
        helper.assertTrue(!rapports.isEmpty() && rapports.get(0) != null, "aucun rapport de bogie");
        return rapports.get(0);
    }

    /** Posé au-dessus d'une ligne de rails, le wagonnet trouve sa voie et s'y tient, centré sur elle. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void t398UnWagonnetSeTientSurDesRails(GameTestHelper helper) {
        poserLaLigne(helper, false);
        AxionEntity wagon = poser(helper, 7.5);
        helper.startSequence()
                .thenIdle(60)
                .thenExecute(() -> {
                    BogieReport rapport = bogie(helper, wagon);
                    helper.assertTrue(rapport.onTrack(), "le bogie n'est pas sur la voie : drapeaux " + rapport.flags());
                    Vec3 ici = helper.relativeVec(wagon.position());
                    helper.assertTrue(Math.abs(ici.x - (LIGNE_X + 0.5)) < 0.01, "écart de côté : " + ici);
                    helper.assertTrue(Math.abs(ici.y - (RAILS_Y + 1.0 / 16.0 + 0.1)) < 0.01, "hauteur : " + ici);
                })
                .thenSucceed();
    }

    /**
     * D6, Q2 : des rails motorisés alimentés poussent le wagonnet, qui les déclare, le long de la voie, vers son avant :
     * posé l'avant vers z = 0, il serait parti vers ce bout, ouvert, et aurait déraillé.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void t398LesRailsMotorisesPoussentLeWagonnet(GameTestHelper helper) {
        poserLaLigne(helper, true);
        AxionEntity wagon = poser(helper, 3.5);
        helper.startSequence()
                .thenWaitUntil(() -> surLaVoie(helper, wagon))
                .thenIdle(20)
                .thenExecute(() -> {
                    BogieReport rapport = bogie(helper, wagon);
                    helper.assertTrue(rapport.onTrack(), "le bogie n'est pas sur la voie : drapeaux " + rapport.flags());
                    helper.assertTrue(Math.abs(rapport.speed()) > 4.0, "vitesse " + rapport.speed());
                    helper.assertTrue(Math.abs(rapport.travel()) > 1.0, "parcours " + rapport.travel());
                    Vec3 ici = helper.relativeVec(wagon.position());
                    helper.assertTrue(Math.abs(ici.x - (LIGNE_X + 0.5)) < 0.01, "écart de côté : " + ici);
                })
                .thenSucceed();
    }

    /** D10 : l'API dit les bogies, les fait dérailler, puis les repose sur la voie. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void t398LApiFaitDeraillerPuisReposeLeWagonnet(GameTestHelper helper) {
        poserLaLigne(helper, false);
        AxionEntity wagon = poser(helper, 7.5);
        Rail[] rails = new Rail[1];
        helper.startSequence()
                .thenWaitUntil(() -> surLaVoie(helper, wagon))
                .thenExecute(() -> {
                    rails[0] = dev.axion.api.AxionApi.get().assemblies().byEntity(wagon)
                            .flatMap(dev.axion.api.assembly.Assembly::rail)
                            .orElseThrow(() -> new net.minecraft.gametest.framework.GameTestAssertException(
                                    "aucun rail à l'API"));
                    helper.assertTrue(rails[0].bogies().size() == 1, "bogies : " + rails[0].bogies());
                    helper.assertTrue("caisse".equals(rails[0].bogies().get(0).name()), "nom du bogie");
                    helper.assertTrue(rails[0].onTrack(), "sur la voie avant de dérailler");
                    rails[0].derail();
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertTrue(rails[0].bogies().get(0).derailed(), "déraillé");
                    rails[0].place();
                })
                .thenIdle(20)
                .thenExecute(() -> helper.assertTrue(rails[0].onTrack(), "reposé sur la voie"))
                .thenSucceed();
    }

    // ---- Tranche 3 : un module de voie à aiguillage (ADR-218 D2, D6 ; T-499) ----

    private static final String MODULE = "axion:test/rails/module_aiguillage";
    private static final String MINE = "axion:test/rails/wagonnet_mine";

    /** L'origine du module : son tronc part de z = 15 vers −Z, au milieu de la colonne x = 12. */
    private static final Vec3 ORIGINE_MODULE = new Vec3(12.5, RAILS_Y, 15.0);

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    /** Le module et, sur la section du lanceur, le wagonnet de mine, l'avant vers −Z. */
    private static AxionEntity[] poserLeModule(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, RAILS_Y + 1.0, 8.0));
        AxionEntity module = AssembliesDeTest.poser(helper, MODULE, ORIGINE_MODULE, DROIT);
        AxionEntity wagon = AssembliesDeTest.poser(helper, MINE, new Vec3(12.5, RAILS_Y + 0.125, 13.8), DROIT);
        return new AxionEntity[] {module, wagon};
    }

    private static dev.axion.api.assembly.Assembly vue(AxionEntity entity) {
        return dev.axion.api.AxionApi.get().assemblies().byEntity(entity)
                .orElseThrow(() -> new net.minecraft.gametest.framework.GameTestAssertException("pas d'assembly"));
    }

    /**
     * T-499 : le lanceur commandé par une variable pousse le wagonnet, l'aiguillage commandé par une autre l'envoie dans
     * la branche gauche, en courbe, où le frein le ralentit ; l'API dit les sections et les aiguillages, et refuse de
     * régler ce qu'une source commande.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300)
    public static void t499UnModuleAiguilleLeWagonnetDansSaCourbe(GameTestHelper helper) {
        AxionEntity[] poses = poserLeModule(helper);
        AxionEntity module = poses[0];
        AxionEntity wagon = poses[1];
        helper.startSequence()
                .thenWaitUntil(() -> surLaVoie(helper, wagon))
                .thenIdle(10)
                .thenExecute(() -> {
                    Vec3 ici = helper.relativeVec(wagon.position());
                    helper.assertTrue(Math.abs(ici.z - 13.8) < 0.05, "le lanceur arrêté le laisse : " + ici);
                    dev.axion.api.vehicle.RailTracks voies = vue(module).railTracks()
                            .orElseThrow(() -> new net.minecraft.gametest.framework.GameTestAssertException(
                                    "le module n'a pas de voies à l'API"));
                    helper.assertTrue(voies.tracks().equals(List.of("tronc", "droite", "gauche")),
                            "voies : " + voies.tracks());
                    helper.assertTrue(voies.sections().equals(List.of("lanceur", "frein")),
                            "sections : " + voies.sections());
                    helper.assertTrue(!voies.sectionActive("lanceur") && voies.sectionActive("frein"),
                            "lanceur arrêté, frein en marche");
                    helper.assertTrue(!voies.setSection("lanceur", true), "une source commande le lanceur");
                    helper.assertTrue(!voies.setSwitch("aiguille", 1), "une source commande l'aiguillage");
                    vue(module).variables().set("aiguille", 1);
                    vue(module).variables().set("depart", 1);
                    helper.assertTrue(voies.switchBranch("aiguille") == 1, "branche gauche");
                })
                .thenIdle(90)
                .thenExecute(() -> {
                    BogieReport rapport = bogie(helper, wagon);
                    Vec3 ici = helper.relativeVec(wagon.position());
                    helper.assertTrue(rapport.onTrack(), "sur la voie : drapeaux " + rapport.flags());
                    helper.assertTrue(ici.x < 7.5, "dans la branche gauche, passé la courbe : " + ici);
                    helper.assertTrue(Math.abs(ici.z - 4.0) < 0.05, "sur l'axe de la branche : " + ici);
                    helper.assertTrue(Math.abs(rapport.speed()) <= 0.6, "freiné : " + rapport.speed());
                })
                .thenSucceed();
    }

    /** T-499 : tout droit, le wagonnet lancé arrive au heurtoir du bout de la branche droite et y reste, sans rebond. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300)
    public static void t499LeHeurtoirDuModuleArreteSansRenvoyer(GameTestHelper helper) {
        AxionEntity[] poses = poserLeModule(helper);
        AxionEntity module = poses[0];
        AxionEntity wagon = poses[1];
        double[] auBout = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> surLaVoie(helper, wagon))
                .thenExecute(() -> vue(module).variables().set("depart", 1))
                .thenIdle(80)
                .thenExecute(() -> auBout[0] = helper.relativeVec(wagon.position()).z)
                .thenIdle(20)
                .thenExecute(() -> {
                    BogieReport rapport = bogie(helper, wagon);
                    Vec3 ici = helper.relativeVec(wagon.position());
                    // Le bout de la branche droite est à z = 15 − 14 ; l'essieu avant est à 0,38 devant le centre.
                    helper.assertTrue(Math.abs(ici.z - 1.38) < 0.05, "arrêté au heurtoir : " + ici);
                    helper.assertTrue(Math.abs(ici.z - auBout[0]) < 0.01, "sans rebond : " + auBout[0] + " → " + ici.z);
                    helper.assertTrue(Math.abs(ici.x - 12.5) < 0.01, "tout droit : " + ici);
                    helper.assertTrue(rapport.onTrack() && Math.abs(rapport.speed()) < 0.05, "à l'arrêt, sur la voie");
                })
                .thenSucceed();
    }
}
