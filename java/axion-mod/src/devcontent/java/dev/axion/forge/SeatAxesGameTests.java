package dev.axion.forge;

import dev.axion.seat.Gaze;
import dev.axion.seat.VehicleInput;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-208 D1, D2 : les axes de siège au serveur, par de vraies entrées. La definition {@code axion:test/siege_axes}
 * donne au conducteur un levier de gaz ({@code progressive}) et une barre ({@code return}), au passager un treuil qui
 * mène la variable {@code fleche}. {@code axion:test/siege_regard} donne au tireur le regard et une tourelle à la souris
 * (D4).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class SeatAxesGameTests {

    private static final String DEFINITION = "axion:test/siege_axes";

    private static final String REGARD = "axion:test/siege_regard";

    /** Le dessus de la dalle du gabarit {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private SeatAxesGameTests() {}

    private static VehicleInput commandes(int... tenues) {
        int flags = 0;
        for (int commande : tenues) {
            flags |= 1 << (commande - 1);
        }
        return new VehicleInput(0f, 0f, 0f, 0f, 0f, (byte) 0, flags);
    }

    private static void envoyer(GameTestHelper helper, AxionEntity assembly, ServerPlayer joueur, int siege,
            int combien, VehicleInput entree) {
        for (int i = 0; i < combien; i++) {
            String faute = assembly.receiveInput(joueur, siege, entree);
            helper.assertTrue(faute == null, "entrée refusée : " + faute);
        }
    }

    private static void proche(GameTestHelper helper, double valeur, double attendue, String quoi) {
        helper.assertTrue(Math.abs(valeur - attendue) < 1e-6, quoi + " : " + valeur + ", " + attendue + " attendu");
    }

    /**
     * Cinq entrées d'un coup font cinq pas, celles que la file saute comprises ; muet, le levier reste et la barre
     * revient ; quitté, le levier garde sa position, et le véhicule sans conducteur ne reçoit plus d'entrée (D8).
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void lesAxesAvancentParEntree(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, DEFINITION, new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        ServerPlayer conducteur = SiegesGameTests.joueur(helper, "conducteur_axes");
        ServerPlayer passager = SiegesGameTests.joueur(helper, "passager_axes");
        int silence = (int) (AxionEntities.inputTimeoutMillis() / 50 + 3);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    helper.assertTrue(assembly.sit(conducteur, 0), "assis au volant");
                    helper.assertTrue(assembly.sit(passager, 1), "assis au siège passager");
                    envoyer(helper, assembly, conducteur, 0, 5, commandes(1, 3));
                    envoyer(helper, assembly, passager, 1, 2, commandes(1));
                })
                .thenExecuteAfter(4, () -> {
                    proche(helper, assembly.seatInput(0).throttle(), 0.25, "cinq entrées, cinq pas de gaz");
                    proche(helper, assembly.seatInput(0).steer(), 1.0, "la barre à sa borne");
                    proche(helper, assembly.variables().get(0), 0.1, "le treuil du passager, deux pas");
                })
                .thenIdle(silence + 15)
                .thenExecute(() -> {
                    proche(helper, assembly.seatInput(0).throttle(), 0.25, "entrées tues : le levier reste");
                    proche(helper, assembly.seatInput(0).steer(), 0.0, "entrées tues : la barre est revenue");
                    proche(helper, assembly.variables().get(0), 0.1, "le treuil reste");
                    conducteur.stopRiding();
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(!assembly.driverInput().present(), "plus de conducteur");
                    proche(helper, assembly.driverInput().input().throttle(), 0.0, "sans conducteur, aucune entrée");
                    proche(helper, assembly.seatInput(0).throttle(), 0.25, "quitté : le levier garde sa position");
                    passager.stopRiding();
                })
                .thenSucceed();
    }

    /**
     * T-1188 : au serveur, une compensation s'ajoute une seule fois à l'entrée — entrée reçue, muette, siège quitté —, un
     * manche analogique mène l'axe à rappel en proportion, et la remise à zéro la ramène au neutre.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void laCompensationEtLeManche(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, "axion:test/siege_compense",
                new Vec3(4.5, DESSUS_DALLE, 4.5), new float[] {0f, 0f, 0f, 1f});
        ServerPlayer pilote = SiegesGameTests.joueur(helper, "pilote_compense");
        VehicleInput manche = new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0, 0.3f, -0.5f, 0f);
        int silence = (int) (AxionEntities.inputTimeoutMillis() / 50 + 3);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    helper.assertTrue(assembly.sit(pilote, 0), "assis au poste");
                    envoyer(helper, assembly, pilote, 0, 5, commandes(9, 12));
                })
                .thenExecuteAfter(4, () -> {
                    proche(helper, assembly.seatInput(0).pitch(), 0.1, "cinq entrées de compensation, manche au neutre");
                    proche(helper, assembly.seatInput(0).roll(), 0.1, "la compensation de roulis");
                    envoyer(helper, assembly, pilote, 0, 4, manche);
                })
                .thenExecuteAfter(4, () -> {
                    proche(helper, assembly.seatInput(0).pitch(), 0.4, "le manche à 0,3 et la compensation");
                    proche(helper, assembly.seatInput(0).roll(), -0.4, "le roulis du périphérique et sa compensation");
                    proche(helper, assembly.seatInput(0).throttle(), 0.0, "un contrôle que rien ne mène au siège");
                })
                .thenIdle(silence + 15)
                .thenExecute(() -> {
                    proche(helper, assembly.seatInput(0).pitch(), 0.1, "entrées tues : le manche revient, pas elle");
                    envoyer(helper, assembly, pilote, 0, 1, commandes(11));
                })
                .thenExecuteAfter(2, () -> {
                    proche(helper, assembly.seatInput(0).pitch(), 0.0, "remise à zéro");
                    proche(helper, assembly.seatInput(0).roll(), 0.1, "l'autre compensation reste");
                    pilote.stopRiding();
                })
                .thenIdle(3)
                .thenExecute(() -> proche(helper, assembly.seatInput(0).roll(), 0.1, "siège quitté : elle reste"))
                .thenSucceed();
    }

    private static dev.axion.api.assembly.Assembly vueDe(GameTestHelper helper, AxionEntity assembly) {
        dev.axion.api.assembly.Assembly vue = dev.axion.api.AxionApi.get().assemblies().byEntity(assembly).orElse(null);
        helper.assertTrue(vue != null, "l'API voit l'assembly");
        return vue;
    }

    /**
     * ADR-208 D4 : le regard des entrées se lit par l'API et par la source, la souris mène la tourelle, et un siège
     * quitté n'a plus de regard.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void leRegardEtLaSouris(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, REGARD, new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        ServerPlayer tireur = SiegesGameTests.joueur(helper, "tireur_regard");
        VehicleInput vise = VehicleInput.NONE.withGaze(Gaze.look(90, 30).withMouse(10, 0));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    helper.assertTrue(assembly.sit(tireur, 0), "assis à la tourelle");
                    envoyer(helper, assembly, tireur, 0, 3, vise);
                })
                .thenExecuteAfter(5, () -> {
                    proche(helper, assembly.variables().get(0), 0.3, "trois entrées de dix degrés à 0,01");
                    dev.axion.api.assembly.SeatLook regard = vueDe(helper, assembly).look("tireur").orElse(null);
                    helper.assertTrue(regard != null, "le tireur a un regard");
                    helper.assertTrue(Math.abs(regard.yaw() - Math.PI / 2) < 1e-3, "lacet " + regard.yaw());
                    helper.assertTrue(Math.abs(regard.pitch() - Math.PI / 6) < 1e-3, "tangage " + regard.pitch());
                    helper.assertTrue(Math.abs(vueDe(helper, assembly).source("seat.tireur.look_yaw") - Math.PI / 2)
                            < 1e-3, "la source dit le même regard");
                    helper.assertTrue(vueDe(helper, assembly).look("passager").isEmpty(),
                            "un siège qui ne le demande pas n'a pas de regard");
                    tireur.stopRiding();
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(vueDe(helper, assembly).look("tireur").isEmpty(), "siège quitté : plus de regard");
                    proche(helper, vueDe(helper, assembly).source("seat.tireur.look_yaw"), 0.0, "droit devant");
                    proche(helper, assembly.variables().get(0), 0.3, "la tourelle reste");
                })
                .thenSucceed();
    }
}
