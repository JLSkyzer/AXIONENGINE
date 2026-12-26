package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.Parameters;
import dev.axion.api.attach.AttachResult;
import dev.axion.api.attach.Release;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * CAP-102, ADR-229 : le réservoir largable, sur le serveur et la vraie physique. Attaché, il verse 4 unités par seconde dans
 * la réserve de son porteur qui accepte son contenu, et chacun pèse ce qu'il porte ; largué, il emporte ce qui lui reste.
 *
 * <p>Le porteur ({@code axion:test/porteur_alimente}) et le réservoir ({@code axion:test/reservoir_largable}) ont le modèle du
 * maillon, sans pesanteur ; la tuyère du porteur pousse d'un newton et brûle 1 unité par seconde.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class ReservoirLargableGameTests {

    private static final float[] DROIT = {0f, 0f, 0f, 1f};
    private static final double HAUT = 8.0;

    private ReservoirLargableGameTests() {}

    private static Assembly vue(AxionEntity entite) {
        return ForgeAxionApi.view(entite);
    }

    private static AxionEntity porteur(GameTestHelper helper) {
        return AssembliesDeTest.poser(helper, "axion:test/porteur_alimente", new Vec3(6.0, HAUT, 8.0), DROIT);
    }

    private static AxionEntity reservoir(GameTestHelper helper) {
        return AssembliesDeTest.poser(helper, "axion:test/reservoir_largable", new Vec3(7.2, HAUT, 8.0), DROIT);
    }

    private static void prets(GameTestHelper helper, AxionEntity... entites) {
        for (AxionEntity entite : entites) {
            helper.assertTrue(entite.simulated() && entite.parameters() != null, "les deux corps");
        }
    }

    private static void attacher(GameTestHelper helper, AxionEntity porteur, AxionEntity reservoir) {
        AttachResult posee = vue(porteur).attachments().attach("avant", vue(reservoir), "arriere", "rigid");
        helper.assertTrue(posee.attached(), "attachés : " + posee.message());
    }

    private static void contenir(AxionEntity entite, String reserve, double quantite) {
        vue(entite).energy().store(reserve).orElseThrow().set(quantite);
    }

    private static double masse(AxionEntity entite) {
        return entite.parameters().value(entite.parameters().tuning().indexOf(Parameters.MASS));
    }

    private static String etat(AxionEntity porteur, AxionEntity reservoir) {
        return "porteur " + porteur.storeAmount(0) + ", réservoir " + reservoir.storeAmount(0);
    }

    /** Il verse, rien ne se perd, les masses suivent, le robinet le coupe ; largué, il garde ce qui lui reste. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600)
    public static void cap102_AttacheIlVerseLargueIlEmporteLeReste(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, 2.0, 8.0));
        AxionEntity porteur = porteur(helper);
        AxionEntity reservoir = reservoir(helper);
        double[] garde = new double[2];
        helper.startSequence()
                .thenWaitUntil(() -> prets(helper, porteur, reservoir))
                .thenExecute(() -> {
                    contenir(porteur, "principal", 10.0);
                    contenir(porteur, "eau", 0.0);
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(porteur.storeAmount(0) == 10.0 && reservoir.storeAmount(0) == 60.0,
                            "détaché, rien ne coule : " + etat(porteur, reservoir));
                    attacher(helper, porteur, reservoir);
                })
                .thenWaitUntil(() -> helper.assertTrue(porteur.storeAmount(0) > 15.0,
                        "il verse : " + etat(porteur, reservoir)))
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(porteur.storeAmount(0) + reservoir.storeAmount(0) - 70.0) < 1e-3,
                            "rien ne se perd : " + etat(porteur, reservoir));
                    helper.assertTrue(porteur.storeAmount(1) == 0.0, "pas dans la réserve d'eau");
                    helper.assertTrue(Math.abs(masse(porteur) - (200.0 + 0.8 * porteur.storeAmount(0))) < 0.3
                            && Math.abs(masse(reservoir) - (20.0 + 0.8 * reservoir.storeAmount(0))) < 0.3,
                            "chacun pèse ce qu'il porte : " + masse(porteur) + " et " + masse(reservoir) + " kg ; "
                                    + etat(porteur, reservoir));
                    String vu = String.join(" | ", ParametresGameTests.commande(helper.getLevel().getServer(),
                            "axion energy " + reservoir.getUUID()));
                    helper.assertTrue(vu.contains("se verse par le socket arriere : 4.0000 par seconde, une assembly y est"
                            + " attachée"), "la commande le dit : " + vu);
                    // Le robinet : une variable de la fiche, qui multiplie le débit par zéro.
                    reservoir.variables().set(reservoir.variables().declared().indexOf("robinet"), 0.0, "test");
                })
                .thenIdle(5)
                .thenExecute(() -> garde[0] = porteur.storeAmount(0))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(porteur.storeAmount(0) == garde[0], "robinet fermé : " + garde[0] + " puis "
                            + porteur.storeAmount(0));
                    reservoir.variables().set(reservoir.variables().declared().indexOf("robinet"), 1.0, "test");
                })
                .thenWaitUntil(() -> helper.assertTrue(porteur.storeAmount(0) > garde[0] + 2.0,
                        "rouvert, il verse de nouveau : " + etat(porteur, reservoir)))
                .thenExecute(() -> helper.assertTrue(vue(porteur).attachments().detach("avant",
                        Release.noCollisionUntilClear()), "une attache tenait"))
                .thenIdle(5)
                .thenExecute(() -> {
                    garde[0] = porteur.storeAmount(0);
                    garde[1] = reservoir.storeAmount(0);
                    helper.assertTrue(garde[1] > 20.0 && Math.abs(garde[0] + garde[1] - 70.0) < 1e-3,
                            "il emporte ce qui lui reste : " + etat(porteur, reservoir));
                    helper.assertTrue(Math.abs(masse(reservoir) - (20.0 + 0.8 * garde[1])) < 0.3,
                            "et le pèse : " + masse(reservoir));
                })
                .thenIdle(20)
                .thenExecute(() -> helper.assertTrue(porteur.storeAmount(0) == garde[0]
                        && reservoir.storeAmount(0) == garde[1], "largué, plus rien ne coule : "
                                + etat(porteur, reservoir)))
                .thenSucceed();
    }

    /** La tuyère du porteur, presque à sec, tient sur le réservoir ; largué, elle s'éteint au bout de sa réserve. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600)
    public static void cap102_LePorteurTientSurSonReservoir(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, 2.0, 8.0));
        AxionEntity porteur = porteur(helper);
        AxionEntity reservoir = reservoir(helper);
        double[] reste = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> prets(helper, porteur, reservoir))
                .thenExecute(() -> {
                    contenir(porteur, "principal", 0.5);
                    // Le débit d'instance, par l'API : 2 par seconde au lieu de 4, le double de ce que la tuyère brûle.
                    vue(reservoir).parameters().modify(new dev.axion.api.assembly.Modifier("axion_test:debit",
                            Parameters.storeFeed("appoint"), dev.axion.api.assembly.Modifier.Operation.ADD, -2.0));
                    attacher(helper, porteur, reservoir);
                    porteur.variables().set(porteur.variables().declared().indexOf("poussee"), 1.0, "test");
                })
                // 0,5 unité à 1 par seconde : sans réservoir, à sec en une demi-seconde. Trois secondes plus tard, il a pris.
                .thenIdle(60)
                .thenExecute(() -> {
                    helper.assertTrue(porteur.storeAmount(0) > 1.0, "la tuyère tient sur le réservoir : "
                            + etat(porteur, reservoir));
                    helper.assertTrue(porteur.storeAmount(0) + reservoir.storeAmount(0) < 58.5,
                            "et elle brûle : " + etat(porteur, reservoir));
                    contenir(porteur, "principal", 0.5);
                    helper.assertTrue(vue(porteur).attachments().detach("avant", Release.noCollisionUntilClear()),
                            "une attache tenait");
                })
                .thenIdle(3)
                .thenExecute(() -> reste[0] = reservoir.storeAmount(0))
                .thenWaitUntil(() -> helper.assertTrue(porteur.storeAmount(0) == 0.0, "largué, à sec : "
                        + etat(porteur, reservoir)))
                .thenExecute(() -> helper.assertTrue(reservoir.storeAmount(0) == reste[0] && reste[0] > 40.0,
                        "le réservoir garde le sien : " + etat(porteur, reservoir)))
                .thenSucceed();
    }

    /** Déchargés pendant qu'il verse, puis rechargés : les contenus, l'attache et le versement reviennent. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600)
    public static void cap102_LaSauvegardeRendLesContenusEtLeVersement(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, 2.0, 8.0));
        AxionEntity[] duo = {porteur(helper), reservoir(helper)};
        double[] garde = new double[2];
        helper.startSequence()
                .thenWaitUntil(() -> prets(helper, duo))
                .thenExecute(() -> {
                    contenir(duo[0], "principal", 5.0);
                    attacher(helper, duo[0], duo[1]);
                })
                .thenWaitUntil(() -> helper.assertTrue(duo[0].storeAmount(0) > 8.0, "il verse : "
                        + etat(duo[0], duo[1])))
                .thenExecute(() -> {
                    garde[0] = duo[0].storeAmount(0);
                    garde[1] = duo[1].storeAmount(0);
                    net.minecraft.nbt.CompoundTag a = AttachesGameTests.decharger(helper, duo[0]);
                    net.minecraft.nbt.CompoundTag b = AttachesGameTests.decharger(helper, duo[1]);
                    duo[0] = AttachesGameTests.recharger(helper, a);
                    duo[1] = AttachesGameTests.recharger(helper, b);
                })
                .thenWaitUntil(() -> {
                    prets(helper, duo);
                    helper.assertTrue(vue(duo[0]).attachments().list().size() == 1, "l'attache est rétablie");
                })
                .thenExecute(() -> helper.assertTrue(duo[0].storeAmount(0) >= garde[0] - 1e-3
                        && Math.abs(duo[0].storeAmount(0) + duo[1].storeAmount(0) - garde[0] - garde[1]) < 1e-2,
                        "les contenus gardés, " + garde[0] + " et " + garde[1] + " : " + etat(duo[0], duo[1])))
                .thenWaitUntil(() -> helper.assertTrue(duo[0].storeAmount(0) > garde[0] + 3.0,
                        "et il verse encore : " + etat(duo[0], duo[1])))
                .thenSucceed();
    }
}
