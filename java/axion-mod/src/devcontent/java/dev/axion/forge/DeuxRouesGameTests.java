package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.seat.VehicleInput;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * T-389 (ADR-215, tranche 3) : la moto d'exemple en jeu, par les gestes du joueur — droite sur sa béquille sans pilote ;
 * montée au clic, elle part droite, se penche du côté où le guidon tourne, des deux côtés, sans tomber ; arrêtée et
 * quittée, elle reste droite. Un choc la couche ; un pilote qui remonte dessus à l'arrêt la relève. Contenu de
 * développement, jamais empaqueté.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class DeuxRouesGameTests {

    /** Le dessus de la dalle des gabarits {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final String MOTO = "axion:example/moto";

    /** La vitesse tenue en virage, en m/s : le pilote coupe les gaz au-dessus. */
    private static final double VITESSE = 5.0;

    private DeuxRouesGameTests() {}

    /**
     * L'inclinaison du cadre, positive à droite : son haut, sur la droite de son avant projeté à l'horizontale, contre
     * la verticale.
     */
    static double inclinaison(AxionEntity moto) {
        Quaternionf q = moto.bodyRotation();
        Vector3f haut = q.transform(new Vector3f(0f, 1f, 0f));
        Vector3f avant = q.transform(new Vector3f(0f, 0f, -1f));
        double longueur = Math.hypot(avant.x, avant.z);
        double droiteX = -avant.z / longueur;
        double droiteZ = avant.x / longueur;
        return Math.atan2(haut.x * droiteX + haut.z * droiteZ, haut.y);
    }

    /** Le tangage du cadre, positif nez levé. */
    static double tangage(AxionEntity moto) {
        Vector3f avant = moto.bodyRotation().transform(new Vector3f(0f, 0f, -1f));
        return Math.asin(Math.max(-1f, Math.min(1f, avant.y)));
    }

    /** Ce que le pilote fait, sa vitesse et l'attitude de la moto : la phrase d'un échec. */
    private static String etat(AxionEntity moto, String etape) {
        return String.format(java.util.Locale.ROOT, "%s, %.2f m/s, inclinaison %.3f, tangage %.3f", etape,
                vitesse(moto), inclinaison(moto), tangage(moto));
    }

    private static double vitesse(AxionEntity moto) {
        Vec3 v = moto.currentVelocity(false);
        return Math.hypot(v.x, v.z);
    }

    /**
     * Le pilote tient la vitesse comme au clavier : les gaz à fond sous {@link #VITESSE}, coupés au-dessus ; le guidon
     * à {@code steer}.
     */
    private static VehicleInput tenir(AxionEntity moto, float steer) {
        float gaz = vitesse(moto) < VITESSE ? 1f : 0f;
        return new VehicleInput(gaz, 0f, steer, 0f, 0f, (byte) 0, 0);
    }

    @GameTest(template = "test/plancher_48", timeoutTicks = 1200)
    public static void t389LaMotoDExempleSePencheDansSesViragesEtTientSurSaBequille(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(24.0, DESSUS_DALLE, 24.0));
        AxionEntity moto = AssembliesDeTest.poser(helper, MOTO, new Vec3(18.5, DESSUS_DALLE + 0.05, 42.5),
                new float[] {0f, 0f, 0f, 1f});
        Assembly api = AxionApi.get().assemblies().byEntity(moto).orElseThrow();
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "moto");
        // Ce que le pilote commande à ce tick : null, il ne touche à rien ; -1 pour le guidon, la vitesse tenue.
        float[] guidon = {Float.NaN};
        boolean[] freine = {false};
        double[] pire = {0.0};
        double[] penche = {0.0};
        String[] etape = {"sur sa béquille"};
        helper.onEachTick(() -> {
            if (moto.hasPhysicalBounds() && moto.seatingKnown()) {
                pire[0] = Math.max(pire[0], Math.abs(inclinaison(moto)));
                helper.assertTrue(api.source("balance.fallen") == 0.0, "elle ne tombe pas : " + etat(moto, etape[0]));
            }
            if (joueur.getVehicle() != moto) {
                return;
            }
            VehicleInput entree = freine[0] ? new VehicleInput(0f, 1f, 0f, 0f, 0f, (byte) 0, 0)
                    : Float.isNaN(guidon[0]) ? VehicleInput.NONE : tenir(moto, guidon[0]);
            helper.assertTrue(moto.receiveInput(joueur, 0, entree) == null, "l'entrée est reçue");
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(moto.hasPhysicalBounds() && moto.seatingKnown(),
                        "la moto est simulée"))
                .thenIdle(40)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(inclinaison(moto)) < 0.03,
                            "sans pilote, droite sur sa béquille : " + inclinaison(moto));
                    helper.assertTrue(api.vehicle().isPresent() && api.vehicle().get().state().balance().isPresent(),
                            "elle déclare son équilibre");
                    InteractionResult resultat = SiegesGameTests.cliquer(moto, joueur, 0.5f, 0.6f, 0.5f);
                    helper.assertTrue(resultat == InteractionResult.CONSUME, "le clic n'assoit pas : " + resultat);
                    helper.assertTrue(joueur.getVehicle() == moto && moto.seatOf(joueur) == 0, "au siège pilote");
                    guidon[0] = 0f;
                    etape[0] = "départ";
                })
                .thenWaitUntil(() -> helper.assertTrue(vitesse(moto) > VITESSE - 0.5,
                        "elle part : " + vitesse(moto) + " m/s"))
                .thenExecute(() -> etape[0] = "ligne droite")
                .thenIdle(40)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(inclinaison(moto)) < 0.08,
                            "en ligne droite, droite : " + inclinaison(moto));
                    guidon[0] = 1f;
                    etape[0] = "virage à droite";
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    penche[0] = inclinaison(moto);
                    helper.assertTrue(penche[0] > 0.1, "à droite, penchée à droite : " + penche[0]);
                    guidon[0] = -1f;
                    etape[0] = "virage à gauche";
                })
                .thenIdle(90)
                .thenExecute(() -> {
                    helper.assertTrue(inclinaison(moto) < -0.1, "à gauche, penchée à gauche : " + inclinaison(moto)
                            + " (à droite : " + penche[0] + ")");
                    freine[0] = true;
                    etape[0] = "freinage";
                })
                .thenWaitUntil(() -> helper.assertTrue(vitesse(moto) < 0.3, "elle s'arrête : " + vitesse(moto)))
                .thenExecute(() -> {
                    freine[0] = false;
                    guidon[0] = Float.NaN;
                    joueur.stopRiding();
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(inclinaison(moto)) < 0.05,
                            "quittée à l'arrêt, droite sur sa béquille : " + inclinaison(moto));
                    helper.assertTrue(pire[0] < 0.75 + 0.05, "jamais au-delà de max_lean : " + pire[0]);
                })
                .thenSucceed();
    }

    @GameTest(template = "test/plancher_16", timeoutTicks = 800)
    public static void t389UnChocCoucheLaMotoEtSonPiloteLaReleveALArret(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity moto = AssembliesDeTest.poser(helper, MOTO, new Vec3(8.5, DESSUS_DALLE + 0.05, 8.5),
                new float[] {0f, 0f, 0f, 1f});
        Assembly api = AxionApi.get().assemblies().byEntity(moto).orElseThrow();
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "moto_chute");
        helper.onEachTick(() -> {
            if (joueur.getVehicle() == moto) {
                helper.assertTrue(moto.receiveInput(joueur, 0, VehicleInput.NONE) == null, "l'entrée est reçue");
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(moto.hasPhysicalBounds() && moto.seatingKnown(),
                        "la moto est simulée"))
                .thenIdle(40)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(inclinaison(moto)) < 0.03, "droite : " + inclinaison(moto));
                    // Un choc de côté, en haut du cadre : bien au-delà de ce que la béquille retient.
                    Vec3 haut = moto.position().add(0.0, 1.0, 0.0);
                    api.applyImpulse(new Vec3(600.0, 0.0, 0.0), haut);
                })
                .thenWaitUntil(() -> helper.assertTrue(api.source("balance.fallen") == 1.0
                        && Math.abs(inclinaison(moto)) > 1.0, "couchée : " + inclinaison(moto)))
                .thenIdle(60)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(inclinaison(moto)) > 1.0,
                            "sans pilote, elle reste couchée : " + inclinaison(moto));
                    InteractionResult resultat = SiegesGameTests.cliquer(moto, joueur, 0f, 0.6f, 0f);
                    helper.assertTrue(resultat == InteractionResult.CONSUME, "le clic n'assoit pas : " + resultat);
                    helper.assertTrue(joueur.getVehicle() == moto, "au siège pilote");
                })
                .thenWaitUntil(() -> helper.assertTrue(api.source("balance.fallen") == 0.0
                        && Math.abs(inclinaison(moto)) < 0.05, "relevée : " + inclinaison(moto)))
                .thenExecute(joueur::stopRiding)
                .thenIdle(40)
                .thenExecute(() -> helper.assertTrue(Math.abs(inclinaison(moto)) < 0.05,
                        "quittée, droite sur sa béquille : " + inclinaison(moto)))
                .thenSucceed();
    }
}
