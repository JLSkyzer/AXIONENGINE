package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.physics.BodyFrame;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * T-1034 (ADR-216, précision du 2026-12-23 ; CAP-14, CAP-77, CAP-78) : un corps qu'un joint commandé mène emporte ce qui est posé
 * dessus — une plateforme qui monte, une rampe qui s'incline, un portillon qui tourne —, entités comme assemblies ; et un tapis
 * fixe d'un seul corps porte sur toute sa longueur. Sur {@code axion:example/loading_dock}, mené par les boutons de son pupitre.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class CorpsPorteursGameTests {

    /** Où le quai est posé : le dessus de la dalle du gabarit {@code plancher_16}. */
    private static final Vec3 QUAI = new Vec3(8.75, SurfacesMobilesGameTests.DESSUS_DALLE, 8.5);

    /** Un corps emporte son passager sans qu'il glisse de plus de ce qui sépare deux ticks. */
    private static final double GLISSE = 0.05;

    private CorpsPorteursGameTests() {}

    private static AxionEntity quai(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, SurfacesMobilesGameTests.DESSUS_DALLE, 8.0));
        return AssembliesDeTest.poser(helper, "axion:example/loading_dock", QUAI, SurfacesMobilesGameTests.IDENTITE);
    }

    private static void simule(GameTestHelper helper, AxionEntity quai) {
        helper.assertTrue(quai.hasPhysicalBounds() && quai.collisionPoses() != null && quai.netState() != null
                && quai.netState().bodies().size() == 3, "le quai est simulé, ses trois corps mobiles");
    }

    /** Clique le bouton du pupitre qui est à {@code x}, depuis un bloc derrière lui. */
    private static void cliquer(GameTestHelper helper, AxionEntity quai, ServerPlayer joueur, double x) {
        double yeux = joueur.getEyeHeight();
        joueur.moveTo(quai.getX() + x, quai.getY(), quai.getZ() + 3.75, 180.0f,
                (float) -Math.toDegrees(Math.atan2(0.82 - yeux, 1.0)));
        joueur.setYHeadRot(180.0f);
        InteractionResult resultat = quai.interact(joueur, InteractionHand.MAIN_HAND);
        helper.assertTrue(resultat == InteractionResult.CONSUME, "le clic sur le bouton en x = " + x + " : " + resultat);
    }

    private static double position(AxionEntity quai, String joint) {
        Assembly api = AxionApi.get().assemblies().byEntity(quai).orElseThrow();
        return api.joints().view(joint).orElseThrow().position();
    }

    /** {@return la place d'une entité dans le repère d'un corps du quai} */
    private static double[] place(AxionEntity quai, int corps, Entity entite) {
        return BodyFrame.toLocal(quai.collisionPoses(), corps, entite.getX(), entite.getY(), entite.getZ());
    }

    private static double ecart(double[] a, double[] b) {
        return Math.sqrt(Math.pow(a[0] - b[0], 2) + Math.pow(a[1] - b[1], 2) + Math.pow(a[2] - b[2], 2));
    }

    private static int corpsDe(GameTestHelper helper, AxionEntity quai, Entity entite, String quoi) {
        CarrySupports.Support support = CarrySupports.of(entite);
        helper.assertTrue(support != null && support.assembly() == quai, quoi);
        return support.body();
    }

    /** La plateforme monte de trois blocs avec un cochon et une caisse, les redescend, et aucun des deux ne glisse. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 900, batch = "adr216_porteurs")
    public static void t1034_laPlateformeMonteUnCochonEtUneCaisse(GameTestHelper helper) {
        AxionEntity quai = quai(helper);
        AxionEntity caisse = AssembliesDeTest.poser(helper, "axion:example/crate", QUAI.add(-3.3, 0.25, 0.0),
                SurfacesMobilesGameTests.IDENTITE);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "quai_plateau");
        Pig cochon = EntityType.PIG.create(helper.getLevel());
        double[][] avant = new double[3][];
        int[] corps = new int[1];
        helper.startSequence()
                .thenWaitUntil(() -> simule(helper, quai))
                .thenExecute(() -> SurfacesMobilesGameTests.poserCochon(helper, cochon, QUAI.add(-4.8, 1.2, 0.0)))
                .thenIdle(40)
                .thenExecute(() -> {
                    corps[0] = corpsDe(helper, quai, cochon, "le cochon repose sur la plateforme");
                    avant[0] = place(quai, corps[0], cochon);
                    avant[1] = place(quai, corps[0], caisse);
                    avant[2] = new double[] {cochon.getY(), caisse.getY()};
                    cliquer(helper, quai, joueur, -1.25);
                })
                .thenIdle(120)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(position(quai, "plateau") - 3.0) < 0.06,
                            "la plateforme est en haut : " + position(quai, "plateau"));
                    helper.assertTrue(Math.abs(cochon.getY() - avant[2][0] - 3.0) < 0.1,
                            "le cochon a monté de trois blocs : " + (cochon.getY() - avant[2][0]));
                    helper.assertTrue(Math.abs(caisse.getY() - avant[2][1] - 3.0) < 0.1,
                            "la caisse aussi : " + (caisse.getY() - avant[2][1]));
                    helper.assertTrue(ecart(place(quai, corps[0], cochon), avant[0]) < GLISSE, "le cochon n'a pas glissé : "
                            + ecart(place(quai, corps[0], cochon), avant[0]));
                    helper.assertTrue(ecart(place(quai, corps[0], caisse), avant[1]) < GLISSE, "la caisse non plus : "
                            + ecart(place(quai, corps[0], caisse), avant[1]));
                    cliquer(helper, quai, joueur, -0.75);
                })
                .thenIdle(120)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(cochon.getY() - avant[2][0]) < 0.1, "le cochon est redescendu : "
                            + (cochon.getY() - avant[2][0]));
                    helper.assertTrue(Math.abs(caisse.getY() - avant[2][1]) < 0.1, "la caisse aussi : "
                            + (caisse.getY() - avant[2][1]));
                    helper.assertTrue(ecart(place(quai, corps[0], cochon), avant[0]) < GLISSE, "toujours à sa place : "
                            + ecart(place(quai, corps[0], cochon), avant[0]));
                    helper.assertTrue(cochon.isAlive() && cochon.getHealth() == cochon.getMaxHealth(), "sans dégât");
                    cochon.discard();
                })
                .thenSucceed();
    }

    /** Le portillon tourne de 1,4 rad : le cochon posé sur son marchepied tourne avec lui, à sa place, et y reste. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 700, batch = "adr216_porteurs")
    public static void t1034_lePortillonEmporteCeluiQuiTientSurSonMarchepied(GameTestHelper helper) {
        AxionEntity quai = quai(helper);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "quai_porte");
        Pig cochon = EntityType.PIG.create(helper.getLevel());
        double[][] avant = new double[2][];
        int[] corps = new int[1];
        helper.startSequence()
                .thenWaitUntil(() -> simule(helper, quai))
                .thenExecute(() -> SurfacesMobilesGameTests.poserCochon(helper, cochon, QUAI.add(3.85, 1.3, 0.76)))
                .thenIdle(40)
                .thenExecute(() -> {
                    corps[0] = corpsDe(helper, quai, cochon, "le cochon repose sur le marchepied");
                    avant[0] = place(quai, corps[0], cochon);
                    avant[1] = new double[] {cochon.getX(), 0.0, cochon.getZ()};
                    cliquer(helper, quai, joueur, 0.75);
                })
                .thenIdle(100)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(position(quai, "porte") - 1.4) < 0.05,
                            "le portillon est ouvert : " + position(quai, "porte"));
                    double parcouru = Math.hypot(cochon.getX() - avant[1][0], cochon.getZ() - avant[1][2]);
                    helper.assertTrue(parcouru > 1.9, "le cochon est emporté : " + parcouru + " bloc(s)");
                    helper.assertTrue(ecart(place(quai, corps[0], cochon), avant[0]) < GLISSE, "à sa place sur le marchepied : "
                            + ecart(place(quai, corps[0], cochon), avant[0]));
                    helper.assertTrue(corpsDe(helper, quai, cochon, "toujours porté") == corps[0], "par le même corps");
                    helper.assertTrue(cochon.getHealth() == cochon.getMaxHealth(), "sans dégât");
                    cochon.discard();
                })
                .thenSucceed();
    }

    /** La rampe descend de l'horizontale à 16°, puis remonte : le cochon et la caisse posés dessus y restent. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 900, batch = "adr216_porteurs")
    public static void t1034_laRampeGardeCeQuElleInclineEtReleve(GameTestHelper helper) {
        AxionEntity quai = quai(helper);
        AxionEntity caisse = AssembliesDeTest.poser(helper, "axion:example/crate", QUAI.add(-0.6, 1.05, -3.2),
                SurfacesMobilesGameTests.IDENTITE);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "quai_rampe");
        Pig cochon = EntityType.PIG.create(helper.getLevel());
        double[][] avant = new double[3][];
        int[] corps = new int[1];
        helper.startSequence()
                .thenWaitUntil(() -> simule(helper, quai))
                .thenExecute(() -> SurfacesMobilesGameTests.poserCochon(helper, cochon, QUAI.add(0.6, 2.0, -3.2)))
                .thenIdle(40)
                .thenExecute(() -> {
                    corps[0] = corpsDe(helper, quai, cochon, "le cochon repose sur la rampe");
                    avant[0] = place(quai, corps[0], cochon);
                    avant[1] = place(quai, corps[0], caisse);
                    avant[2] = new double[] {cochon.getY(), caisse.getY()};
                    cliquer(helper, quai, joueur, 0.25);
                })
                .thenIdle(80)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(position(quai, "rampe") + 0.28) < 0.02,
                            "la rampe est baissée : " + position(quai, "rampe"));
                    helper.assertTrue(cochon.getY() < avant[2][0] - 0.25 && caisse.getY() < avant[2][1] - 0.25,
                            "ils sont descendus avec elle : " + (cochon.getY() - avant[2][0]) + ", "
                                    + (caisse.getY() - avant[2][1]));
                    // Une boîte droite s'appuie sur une pente par son coin d'amont : ses pieds sont au plus à
                    // 0,45 × tan(0,28) = 0,13 bloc au-dessus de la face, sa place dans le corps d'autant.
                    helper.assertTrue(ecart(place(quai, corps[0], cochon), avant[0]) < 0.2, "le cochon tient sur la pente : "
                            + ecart(place(quai, corps[0], cochon), avant[0]));
                    helper.assertTrue(ecart(place(quai, corps[0], caisse), avant[1]) < GLISSE, "la caisse aussi : "
                            + ecart(place(quai, corps[0], caisse), avant[1]));
                    cliquer(helper, quai, joueur, -0.25);
                })
                .thenIdle(80)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(position(quai, "rampe")) < 0.02,
                            "la rampe est relevée : " + position(quai, "rampe"));
                    helper.assertTrue(Math.abs(cochon.getY() - avant[2][0]) < 0.1, "le cochon est remonté : "
                            + (cochon.getY() - avant[2][0]));
                    helper.assertTrue(Math.abs(caisse.getY() - avant[2][1]) < 0.1, "la caisse aussi : "
                            + (caisse.getY() - avant[2][1]));
                    cochon.discard();
                })
                .thenSucceed();
    }

    /**
     * Une assembly {@code static} d'un seul corps a l'emprise de ses colliders : un cochon posé à trois blocs du milieu du tapis
     * y repose et suit la bande. Il traversait le tapis hors de son bloc central tant que le natif ne rapportait pas ce corps.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300, batch = "adr216_porteurs")
    public static void t1034_unTapisFixeDUnSeulCorpsPorteSurTouteSaLongueur(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, SurfacesMobilesGameTests.DESSUS_DALLE, 8.0));
        AxionEntity tapis = AssembliesDeTest.poser(helper, "axion:test/tapis_fixe",
                new Vec3(8.5, SurfacesMobilesGameTests.DESSUS_DALLE, 8.5), SurfacesMobilesGameTests.IDENTITE);
        Pig cochon = EntityType.PIG.create(helper.getLevel());
        double[] depart = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(tapis.hasPhysicalBounds() && tapis.collisionPoses() != null,
                        "le tapis fixe a l'emprise de son corps"))
                .thenExecute(() -> {
                    helper.assertTrue(tapis.getBoundingBox().getZsize() > 7.5, "sur toute sa longueur : "
                            + tapis.getBoundingBox());
                    SurfacesMobilesGameTests.poserCochon(helper, cochon,
                            new Vec3(8.5, SurfacesMobilesGameTests.DESSUS_BANDE + 1.0, 11.5));
                })
                .thenWaitUntil(() -> corpsDe(helper, tapis, cochon, "le cochon repose sur le tapis, à trois blocs de son milieu"))
                .thenExecute(() -> depart[0] = cochon.getZ())
                .thenIdle(10)
                .thenExecute(() -> {
                    double parcouru = cochon.getZ() - depart[0];
                    helper.assertTrue(Math.abs(parcouru + 1.0) < 0.15, "il suit la bande : " + parcouru);
                    cochon.discard();
                })
                .thenSucceed();
    }
}
