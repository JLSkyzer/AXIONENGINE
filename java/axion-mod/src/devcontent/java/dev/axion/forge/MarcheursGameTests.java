package dev.axion.forge;

import com.mojang.logging.LogUtils;
import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.net.LegsMessage;
import dev.axion.physics.LegReport;
import java.util.Locale;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Vector3f;
import org.slf4j.Logger;

/**
 * ADR-219 D1 à D4 en jeu, sur les deux marcheurs d'exemple ({@code tools/assets/marcheurs_exemple.py}) : posés sur de
 * vrais blocs ils se tiennent à la hauteur de leur modèle, pieds au sol ; conduits, ils avancent en levant leurs pattes,
 * sans tomber. Chaque essai écrit ses mesures au journal.
 *
 * <p>Le modèle a son origine au sol (§6.5) : la position de l'entité est à 0 du dessus de la dalle quand il se tient
 * comme il est dessiné.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class MarcheursGameTests {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Le dessus de la dalle des gabarits {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    /** Le départ d'une marche : au bout du gabarit de 16 blocs, l'avant (−Z) devant. */
    private static final Vec3 DEPART = new Vec3(8.0, DESSUS_DALLE + 0.02, 14.0);

    private MarcheursGameTests() {}

    /** Un marcheur posé, et ce que ses ticks ont montré depuis le dernier {@link #remettre()}. */
    private static final class Marcheur {
        private final GameTestHelper helper;
        private final AxionEntity entite;
        private final Assembly api;
        private final int pattes;
        private double inclinaisonMax;
        private double hauteurMin = Double.MAX_VALUE;
        private double hauteurMax = -Double.MAX_VALUE;
        private final int[] levers;

        private Marcheur(GameTestHelper helper, String definition, int pattes, Vec3 depart) {
            this.helper = helper;
            this.pattes = pattes;
            this.levers = new int[pattes];
            ObservateursDeTest.declarer(helper, depart);
            entite = AssembliesDeTest.poser(helper, definition, depart, IDENTITE);
            api = AxionApi.get().assemblies().byEntity(entite).orElseThrow();
            helper.onEachTick(this::relever);
        }

        private boolean simule() {
            return entite.hasPhysicalBounds() && entite.legStates().size() == pattes;
        }

        private void relever() {
            if (!simule()) {
                return;
            }
            double h = hauteur();
            double inclinaison = inclinaison();
            helper.assertTrue(Double.isFinite(h) && Double.isFinite(inclinaison), "état non fini");
            inclinaisonMax = Math.max(inclinaisonMax, inclinaison);
            hauteurMin = Math.min(hauteurMin, h);
            hauteurMax = Math.max(hauteurMax, h);
            for (LegsMessage.Leg patte : entite.legStates()) {
                if ((patte.flags() & LegReport.STANCE) == 0) {
                    levers[patte.index()]++;
                }
            }
        }

        private void remettre() {
            inclinaisonMax = 0;
            hauteurMin = Double.MAX_VALUE;
            hauteurMax = -Double.MAX_VALUE;
            java.util.Arrays.fill(levers, 0);
        }

        /** {@return la hauteur de l'origine du modèle au-dessus de la dalle} */
        private double hauteur() {
            return helper.relativeVec(entite.position()).y - DESSUS_DALLE;
        }

        /** {@return le plus grand du tangage et du roulis du tronc, en radians} */
        private double inclinaison() {
            return Math.max(Math.abs(api.source("body.pitch")), Math.abs(api.source("body.roll")));
        }

        /** {@return la hauteur du pied d'une patte au-dessus de la dalle : le dernier point de sa chaîne} */
        private double hauteurDuPied(LegsMessage.Leg patte) {
            float[] points = patte.points();
            int dernier = points.length - 3;
            Vector3f pied = new Vector3f(points[dernier], points[dernier + 1], points[dernier + 2])
                    .rotate(entite.orientation());
            return hauteur() + pied.y;
        }

        /** Tous les pieds en appui, au sol, à la hauteur de la dalle. */
        private void assertPiedsAuSol() {
            for (LegsMessage.Leg patte : entite.legStates()) {
                helper.assertTrue(patte.flags() == (LegReport.STANCE | LegReport.ON_GROUND),
                        "patte " + patte.index() + " : drapeaux " + patte.flags());
                helper.assertTrue(Math.abs(hauteurDuPied(patte)) < 0.05,
                        "pied " + patte.index() + " à " + hauteurDuPied(patte) + " de la dalle");
            }
        }

        private String mesures() {
            return String.format(Locale.ROOT, "hauteur %.3f (min %.3f, max %.3f), inclinaison %.3f (max %.3f) rad, "
                    + "ticks en vol par patte %s", hauteur(), hauteurMin, hauteurMax, inclinaison(), inclinaisonMax,
                    java.util.Arrays.toString(levers));
        }
    }

    /** Posé, le marcheur reste dix secondes à la hauteur de son modèle, droit, à sa place, pieds au sol. */
    private static void seTient(GameTestHelper helper, String definition, int pattes, double masse) {
        Vec3 centre = new Vec3(4.0, DESSUS_DALLE + 0.02, 4.0);
        Marcheur marcheur = new Marcheur(helper, definition, pattes, centre);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(marcheur.simule(), "le marcheur est simulé"))
                .thenIdle(200)
                .thenExecute(() -> {
                    Vec3 ici = helper.relativeVec(marcheur.entite.position());
                    double derive = Math.hypot(ici.x - centre.x, ici.z - centre.z);
                    double pese = marcheur.api.massProperties().orElseThrow().mass();
                    LOGGER.info("AXION essai marcheurs : {} debout : {}, dérive {}, masse {}", definition,
                            marcheur.mesures(), derive, pese);
                    helper.assertTrue(Math.abs(marcheur.hauteur()) < 0.05, "hauteur " + marcheur.hauteur());
                    helper.assertTrue(marcheur.inclinaisonMax < 0.1, "penché de " + marcheur.inclinaisonMax);
                    helper.assertTrue(derive < 0.1, "dérive " + derive);
                    helper.assertTrue(Math.abs(pese - masse) < 0.5, "masse " + pese + ", déclarée " + masse);
                    marcheur.assertPiedsAuSol();
                })
                .thenSucceed();
    }

    /**
     * Conduit par l'accélérateur pendant {@code ticks}, le marcheur avance vers son −Z d'au moins {@code distance}, sans
     * tomber, chaque patte se levant ; l'accélérateur relâché, il s'arrête et se tient, pieds au sol.
     */
    private static void avance(GameTestHelper helper, String definition, int pattes, double gaz, int ticks,
            double distance) {
        Marcheur marcheur = new Marcheur(helper, definition, pattes, DEPART);
        Vec3[] repere = new Vec3[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(marcheur.simule(), "le marcheur est simulé"))
                .thenIdle(40)
                .thenExecute(() -> {
                    marcheur.remettre();
                    repere[0] = marcheur.entite.position();
                    marcheur.entite.drive(new DriverInput(gaz, 0, 0, 0, 0, 0));
                })
                .thenIdle(ticks)
                .thenExecute(() -> {
                    Vec3 parcouru = marcheur.entite.position().subtract(repere[0]);
                    LOGGER.info("AXION essai marcheurs : {} à {} de gaz pendant {} ticks : parcouru x {} z {}, {}",
                            definition, gaz, ticks, parcouru.x, parcouru.z, marcheur.mesures());
                    helper.assertTrue(parcouru.z < -distance, "il avance vers son -Z : " + parcouru);
                    helper.assertTrue(Math.abs(parcouru.x) < 0.25 * -parcouru.z, "tout droit : " + parcouru);
                    helper.assertTrue(marcheur.inclinaisonMax < 0.5, "penché de " + marcheur.inclinaisonMax);
                    helper.assertTrue(marcheur.hauteurMin > -0.2 && marcheur.hauteurMax < 0.2,
                            "hauteur de " + marcheur.hauteurMin + " à " + marcheur.hauteurMax);
                    for (int patte = 0; patte < pattes; patte++) {
                        helper.assertTrue(marcheur.levers[patte] > 0, "la patte " + patte + " ne s'est pas levée");
                    }
                    marcheur.entite.drive(DriverInput.NONE);
                })
                .thenIdle(60)
                .thenExecute(() -> repere[0] = marcheur.entite.position())
                .thenIdle(20)
                .thenExecute(() -> {
                    double encore = marcheur.entite.position().distanceTo(repere[0]);
                    LOGGER.info("AXION essai marcheurs : {} arrêté : encore {}, {}", definition, encore,
                            marcheur.mesures());
                    helper.assertTrue(encore < 0.05, "sans commande il s'arrête ; encore " + encore);
                    helper.assertTrue(marcheur.inclinaison() < 0.1, "penché de " + marcheur.inclinaison());
                    helper.assertTrue(Math.abs(marcheur.hauteur()) < 0.08, "hauteur " + marcheur.hauteur());
                    marcheur.assertPiedsAuSol();
                })
                .thenSucceed();
    }

    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr219_leQuadrupedeSeTientDebout(GameTestHelper helper) {
        seTient(helper, "axion:example/quadruped", 4, 200);
    }

    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr219_leBipedeSeTientDebout(GameTestHelper helper) {
        seTient(helper, "axion:example/biped", 2, 80);
    }

    /** À 35 % de la vitesse de l'allure la plus rapide (2,5 m/s) : 0,875 m/s, au pas. Six secondes. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 500)
    public static void adr219_leQuadrupedeMarcheAuPas(GameTestHelper helper) {
        avance(helper, "axion:example/quadruped", 4, 0.35, 120, 3.5);
    }

    /** À plein gaz : 2,5 m/s, au trot. Quatre secondes. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void adr219_leQuadrupedeTrotte(GameTestHelper helper) {
        avance(helper, "axion:example/quadruped", 4, 1.0, 80, 6.0);
    }

    /** À plein gaz : 0,8 m/s. Six secondes. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 500)
    public static void adr219_leBipedeMarche(GameTestHelper helper) {
        avance(helper, "axion:example/biped", 2, 1.0, 120, 3.0);
    }
}
