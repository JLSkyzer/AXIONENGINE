package dev.axion.forge;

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
 * mène la variable {@code fleche}.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class SeatAxesGameTests {

    private static final String DEFINITION = "axion:test/siege_axes";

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
}
