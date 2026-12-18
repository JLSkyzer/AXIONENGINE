package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import java.util.Locale;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * L'habitacle (ADR-222, CAP-118) : un joueur debout dans une cabine ne la quitte que par sa porte ouverte ; assis, il ne
 * descend que porte ouverte, et une éjection ne se refuse jamais. La cabine ({@code axion:test/habitacle/cabine}, générée
 * par {@code tools/assets/essai_habitacle.py}) a un plancher, un toit, trois parois pleines, une paroi droite percée d'une
 * ouverture de 1,2 bloc, et un vantail qui coulisse sur un joint prismatique que commande la variable {@code porte}.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class HabitacleGameTests {

    private static final String CABINE = "axion:test/habitacle/cabine";

    private static final double DESSUS_DALLE = 2.0;

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    /** Le centre de la cabine, en x et en z, dans le gabarit {@code plancher_16}. */
    private static final double CENTRE = 8.5;

    /** Le dessus du plancher de la cabine, au-dessus de son origine. */
    private static final double PLANCHER = 0.1;

    private HabitacleGameTests() {}

    private static AxionEntity cabine(GameTestHelper helper) {
        Vec3 ici = new Vec3(CENTRE, DESSUS_DALLE + 0.05, CENTRE);
        ObservateursDeTest.declarer(helper, ici);
        return AssembliesDeTest.poser(helper, CABINE, ici, IDENTITE);
    }

    /** Un joueur de survie, simulé, dans la cabine : posé sur son plancher, au milieu. */
    private static dev.axion.forge.net.JoueurSimule[] entrer(GameTestHelper helper, AxionEntity cabine, String nom) {
        dev.axion.forge.net.JoueurSimule[] simule = new dev.axion.forge.net.JoueurSimule[1];
        helper.onEachTick(() -> {
            if (simule[0] != null && simule[0].connecte()) {
                simule[0].tick();
            }
        });
        simule[0] = dev.axion.forge.net.JoueurSimule.rejoindre(helper.getLevel(), nom,
                new Vec3(cabine.getX() - 0.3, cabine.getY() + PLANCHER + 0.3, cabine.getZ()));
        simule[0].joueur().setGameMode(GameType.SURVIVAL);
        return simule;
    }

    /** Déplace le joueur de {@code pas} en petits pas, comme des ticks de marche ; rend l'écart à la cabine. */
    private static void marcher(ServerPlayer joueur, Vec3 pas, int fois) {
        for (int i = 0; i < fois; i++) {
            joueur.move(MoverType.SELF, pas);
        }
    }

    private static String ou(AxionEntity cabine, ServerPlayer joueur) {
        return String.format(Locale.ROOT, "(%.2f, %.2f, %.2f) dans la cabine", joueur.getX() - cabine.getX(),
                joueur.getY() - cabine.getY(), joueur.getZ() - cabine.getZ());
    }

    /**
     * Debout dans la cabine, porte fermée, un joueur est arrêté de tous côtés : par la paroi gauche, l'avant, l'arrière,
     * la paroi droite — où la porte fermée fait corps avec la paroi — et le toit.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void unJoueurDeboutNeTraversePasLesParoisNiLaPorteFermee(GameTestHelper helper) {
        AxionEntity cabine = cabine(helper);
        dev.axion.forge.net.JoueurSimule[][] simule = new dev.axion.forge.net.JoueurSimule[1][];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(cabine.hasPhysicalBounds(), "la cabine est simulée"))
                .thenIdle(30)
                .thenExecute(() -> {
                    simule[0] = entrer(helper, cabine, "habitant");
                    simule[0][0].joueur().move(MoverType.SELF, new Vec3(0.0, -1.0, 0.0));
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    ServerPlayer joueur = simule[0][0].joueur();
                    helper.assertTrue(joueur.getY() - cabine.getY() < PLANCHER + 0.05,
                            "le joueur est posé sur le plancher : " + ou(cabine, joueur));
                    double yPieds = joueur.getY();
                    marcher(joueur, new Vec3(-0.2, 0.0, 0.0), 15);
                    helper.assertTrue(joueur.getX() - cabine.getX() > -1.0 + 0.3 - 0.35,
                            "la paroi gauche l'arrête : " + ou(cabine, joueur));
                    marcher(joueur, new Vec3(0.0, 0.0, -0.2), 20);
                    helper.assertTrue(joueur.getZ() - cabine.getZ() > -2.0 - 0.35,
                            "la paroi de l'avant l'arrête : " + ou(cabine, joueur));
                    marcher(joueur, new Vec3(0.0, 0.0, 0.2), 40);
                    helper.assertTrue(joueur.getZ() - cabine.getZ() < 2.0 + 0.35,
                            "la paroi de l'arrière l'arrête : " + ou(cabine, joueur));
                    // Devant l'ouverture, la porte fermée : le joueur s'y arrête.
                    marcher(joueur, new Vec3(0.0, 0.0, -0.2), 10);
                    marcher(joueur, new Vec3(0.2, 0.0, 0.0), 25);
                    helper.assertTrue(joueur.getX() - cabine.getX() < 1.0 + 0.1,
                            "la porte fermée l'arrête : " + ou(cabine, joueur));
                    // Le toit : on ne monte pas dessus.
                    joueur.move(MoverType.SELF, new Vec3(0.0, 3.0, 0.0));
                    helper.assertTrue(joueur.getY() + joueur.getBbHeight() - cabine.getY() < 2.3 + 0.05,
                            "le toit l'arrête : " + ou(cabine, joueur) + ", pieds à " + yPieds);
                    simule[0][0].quitter();
                })
                .thenSucceed();
    }

    /**
     * La porte ouverte, le même joueur sort : la commande {@code porte} à 1, le vantail coulisse, l'ouverture est libre, et le
     * joueur, poussé vers elle, quitte la cabine ; puis il y rentre, la porte refermée derrière lui l'enferme.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600)
    public static void laPorteOuverteLaisseSortirLeJoueurDebout(GameTestHelper helper) {
        AxionEntity cabine = cabine(helper);
        Assembly vue = ForgeAxionApi.view(cabine);
        dev.axion.forge.net.JoueurSimule[][] simule = new dev.axion.forge.net.JoueurSimule[1][];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(cabine.hasPhysicalBounds(), "la cabine est simulée"))
                .thenIdle(30)
                .thenExecute(() -> {
                    simule[0] = entrer(helper, cabine, "sortant");
                    simule[0][0].joueur().move(MoverType.SELF, new Vec3(0.0, -1.0, 0.0));
                    vue.variables().set("porte", 1.0);
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    ServerPlayer joueur = simule[0][0].joueur();
                    double ouverture = vue.source("joint.coulisse.position");
                    helper.assertTrue(ouverture > 1.1, "le vantail a coulissé de plus de 1,1 : " + ouverture);
                    // Il se place devant l'ouverture, au milieu de la cabine, et marche vers la droite.
                    joueur.setPos(cabine.getX() + 0.5, joueur.getY(), cabine.getZ());
                    marcher(joueur, new Vec3(0.2, 0.0, 0.0), 15);
                    double[] vantail = dev.axion.physics.BodyFrame.toWorld(cabine.collisionPoses(), 1, new double[] {0, 0, 0});
                    helper.assertTrue(joueur.getX() - cabine.getX() > 1.0 + 0.3,
                            "la porte ouverte laisse passer : " + ou(cabine, joueur) + ", vantail à ("
                                    + (vantail[0] - cabine.getX()) + ", " + (vantail[1] - cabine.getY()) + ", "
                                    + (vantail[2] - cabine.getZ()) + ")");
                    // Dehors, il revient et la porte se referme : il reste dedans.
                    joueur.setPos(cabine.getX() + 0.5, joueur.getY(), cabine.getZ());
                    vue.variables().set("porte", 0.0);
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    ServerPlayer joueur = simule[0][0].joueur();
                    helper.assertTrue(vue.source("joint.coulisse.position") < 0.05, "le vantail est refermé");
                    marcher(joueur, new Vec3(0.2, 0.0, 0.0), 15);
                    helper.assertTrue(joueur.getX() - cabine.getX() < 1.0 + 0.1,
                            "la porte refermée l'arrête : " + ou(cabine, joueur));
                    simule[0][0].quitter();
                })
                .thenSucceed();
    }

    /**
     * Assis, le joueur ne descend que porte ouverte : la descente voulue — au sneak — est refusée porte fermée, il reste
     * assis, et la définition dit pourquoi ; la porte ouverte, il descend. Une éjection, elle, passe porte fermée : un passager
     * n'est jamais enfermé.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 600)
    public static void assisOnNeDescendQuePorteOuverte(GameTestHelper helper) {
        AxionEntity cabine = cabine(helper);
        Assembly vue = ForgeAxionApi.view(cabine);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "voyageur_habitacle");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(cabine.hasPhysicalBounds(), "la cabine est simulée"))
                .thenIdle(30)
                .thenExecute(() -> {
                    helper.assertTrue(vue.seat("banc", joueur).seated(), "le joueur s'assoit");
                    helper.assertTrue(joueur.getVehicle() == cabine, "il est assis dans la cabine");
                    joueur.setShiftKeyDown(true);
                })
                .thenExecuteAfter(2, () -> {
                    helper.assertTrue(joueur.getVehicle() == cabine, "porte fermée, la descente est refusée");
                    vue.variables().set("porte", 1.0);
                })
                .thenExecuteAfter(25, () -> joueur.setShiftKeyDown(true))
                .thenExecuteAfter(2, () -> {
                    helper.assertTrue(joueur.getVehicle() == null, "porte ouverte, il descend");
                    vue.variables().set("porte", 0.0);
                    helper.assertTrue(vue.seat("banc", joueur).seated(), "il se rassoit");
                    helper.assertTrue(vue.eject("banc"), "l'éjection a lieu");
                    helper.assertTrue(joueur.getVehicle() == null, "porte fermée, une éjection passe : il n'est jamais enfermé");
                })
                .thenSucceed();
    }
}
