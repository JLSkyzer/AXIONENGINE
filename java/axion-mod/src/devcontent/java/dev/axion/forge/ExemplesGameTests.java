package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.Parameters;
import dev.axion.api.testing.AxionGameTests;
import java.util.List;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * R-1790 : le contenu de démonstration d'AXION se charge entier, et ce qu'il démontre marche. Le serveur des GameTests
 * l'active ({@code axion.content.examples}) : sans eux, un exemple refusé à la compilation passait inaperçu — le buggy
 * l'a été, son capot devenu un corps sans collider. Contenu de développement, jamais empaqueté.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class ExemplesGameTests {

    /** Le dessus de la dalle des gabarits {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final List<String> EXEMPLES = List.of("axion:example/barrier", "axion:example/buggy",
            "axion:example/crate", "axion:example/flag", "axion:example/gearbox", "axion:example/winch_rope");

    private ExemplesGameTests() {}

    /** Chaque definition d'exemple est chargée et compilée ; un refus se nomme, avec sa cause. */
    @GameTest(template = "test/plancher")
    public static void lesExemplesSeChargent(GameTestHelper helper) {
        for (String id : EXEMPLES) {
            AxionGameTests.assertLoaded(helper, id);
        }
        helper.succeed();
    }

    /**
     * ADR-167 D4 : le mode sport du buggy, une variable qui règle trois paramètres — couple +30 %, limiteur +500 tr/min,
     * adhérence +20 % — et les rend à leur base quand on le coupe.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void leModeSportDuBuggy(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity entite = AssembliesDeTest.poser(helper, "axion:example/buggy", new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        Assembly buggy = AxionApi.get().assemblies().byEntity(entite).orElseThrow();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(buggy.parameters().has(Parameters.ENGINE_TORQUE),
                        "le buggy est compilé"))
                .thenExecute(() -> {
                    Parameters parametres = buggy.parameters();
                    double couple = parametres.base(Parameters.ENGINE_TORQUE);
                    helper.assertTrue(parametres.value(Parameters.ENGINE_TORQUE) == couple, "mode sport coupé");
                    buggy.variables().set("sport", 1);
                    helper.assertTrue(Math.abs(parametres.value(Parameters.ENGINE_TORQUE) - couple * 1.3) < 1e-9,
                            "couple : " + parametres.value(Parameters.ENGINE_TORQUE));
                    helper.assertTrue(parametres.value(Parameters.ENGINE_MAX_RPM)
                            == parametres.base(Parameters.ENGINE_MAX_RPM) + 500, "limiteur");
                    helper.assertTrue(parametres.value(Parameters.TIRES_GRIP) == 1.2,
                            "adhérence : " + parametres.value(Parameters.TIRES_GRIP));
                    buggy.variables().set("sport", 0);
                    helper.assertTrue(parametres.value(Parameters.ENGINE_TORQUE) == couple, "coupé : la base");
                })
                .thenSucceed();
    }

    /** L'angle autour de z du corps dont {@code node} est la racine, lu dans l'état publié. */
    private static double angle(AxionEntity entite, String node) {
        int rang = AxionEntities.nodeNames(entite.definitionId()).orElseThrow().indexOf(node);
        float[] q = entite.netState().bodies().stream().filter(corps -> corps.node() == rang).findFirst()
                .orElseThrow(() -> new net.minecraft.gametest.framework.GameTestAssertException("pas de corps " + node))
                .quaternion();
        return 2 * Math.atan2(q[2], q[3]);
    }

    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void leBuggyDExempleSeMonteAuClic(GameTestHelper helper) {
        monterAuClic(helper, "axion:example/buggy", "clic_exemple");
    }

    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void leBuggyDieselDuTemoinSeMonteAuClic(GameTestHelper helper) {
        monterAuClic(helper, "example_addon:diesel_buggy", "clic_diesel");
    }

    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void leBuggyElectriqueDuTemoinSeMonteAuClic(GameTestHelper helper) {
        monterAuClic(helper, "example_addon:electric_buggy", "clic_electrique");
    }

    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void leBuggyHybrideDuTemoinSeMonteAuClic(GameTestHelper helper) {
        monterAuClic(helper, "example_addon:hybrid_buggy", "clic_hybride");
    }

    /**
     * Un buggy livré se monte au clic droit (ADR-158 D2) : un joueur vise son flanc, le rayon du serveur touche le
     * collider du châssis, et le joueur est assis au premier siège. Aucun de ses sièges n'a de collider : sans
     * interaction {@code sit} sur un node porteur, ce clic ne fait rien.
     */
    private static void monterAuClic(GameTestHelper helper, String definition, String nom) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity buggy = AssembliesDeTest.poser(helper, definition, new Vec3(4.5, DESSUS_DALLE + 0.05, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        ServerPlayer joueur = SiegesGameTests.joueur(helper, nom);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(buggy.hasPhysicalBounds() && buggy.seatingKnown(),
                        "le buggy est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    InteractionResult resultat = SiegesGameTests.cliquer(buggy, joueur, 0.3f, 0.5f, 0.5f);
                    helper.assertTrue(resultat == InteractionResult.CONSUME,
                            definition + " : le clic sur le flanc n'assoit pas : " + resultat);
                    helper.assertTrue(joueur.getVehicle() == buggy && buggy.seatOf(joueur) == 0,
                            definition + " : au siège conducteur");
                    joueur.stopRiding();
                })
                .thenSucceed();
    }

    /** Un écart d'angle ramené dans [-π, π[. */
    private static double unTour(double angle) {
        return angle - 2 * Math.PI * Math.floor((angle + Math.PI) / (2 * Math.PI));
    }

    /**
     * T-635 (ADR-201, A67) : le réducteur d'exemple, deux étages de rapport 1/3 — la roue de sortie fait un neuvième du
     * chemin du pignon moteur, dans le même sens (deux engrenages extérieurs).
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void leReducteurDExemple(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity reducteur = AssembliesDeTest.poser(helper, "axion:example/gearbox",
                new Vec3(4.5, DESSUS_DALLE + 0.05, 4.5), new float[] {0f, 0f, 0f, 1f});
        String[] roues = {"pignon_moteur", "roue_sortie"};
        double[] dernier = new double[2];
        double[] parcouru = new double[2];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(reducteur.netState() != null
                        && reducteur.netState().bodies().size() == 3, "trois roues autour du socle"))
                .thenIdle(10)
                .thenExecute(() -> {
                    for (int i = 0; i < 2; i++) {
                        dernier[i] = angle(reducteur, roues[i]);
                    }
                })
                .thenWaitUntil(() -> {
                    for (int i = 0; i < 2; i++) {
                        double a = angle(reducteur, roues[i]);
                        parcouru[i] += unTour(a - dernier[i]);
                        dernier[i] = a;
                    }
                    helper.assertTrue(Math.abs(parcouru[0]) > 4.0, "le pignon moteur a fait 4 rad : " + parcouru[0]);
                    helper.assertTrue(Math.abs(parcouru[1] - parcouru[0] / 9) < 0.15 * Math.abs(parcouru[0] / 9),
                            "la sortie fait un neuvième, même sens : moteur=" + parcouru[0] + ", sortie=" + parcouru[1]);
                })
                .thenSucceed();
    }
}
