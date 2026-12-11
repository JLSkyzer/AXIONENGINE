package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.Transform;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/** ADR-183 D3, D4 (CAP-34) : une assembly se fige, se sauve figée et se mène. */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class GelGameTests {

    /** Le dessus de la dalle du gabarit, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private static final String CAISSE = "axion:test/siege";

    private GelGameTests() {}

    /**
     * {@code /axion freeze} fige une assembly en l'air : ni la pesanteur ni une impulsion ne la déplacent ; sauvée
     * figée, elle l'est encore relue ; {@code off} la rend au moteur, et elle retombe.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_laCommandeFigeUneAssemblyQuiSeGarde(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, CAISSE, new Vec3(4.5, DESSUS_DALLE + 3.0, 4.5), DROIT);
        MinecraftServer serveur = helper.getLevel().getServer();
        Vec3[] place = new Vec3[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    java.util.List<String> reponse = ParametresGameTests.commande(serveur,
                            "axion freeze " + assembly.getUUID());
                    helper.assertTrue(reponse.size() == 1 && reponse.get(0).contains("figée"), "réponse : " + reponse);
                    helper.assertTrue(ForgeAxionApi.view(assembly).isFrozen(), "l'API la dit figée");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    place[0] = assembly.position();
                    ForgeAxionApi.view(assembly).applyImpulse(new Vec3(5000.0, 0.0, 0.0), null);
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(assembly.position().distanceTo(place[0]) < 0.01,
                            "figée, elle ne bouge pas : " + assembly.position() + " pour " + place[0]);
                    CompoundTag sauvegarde = new CompoundTag();
                    assembly.saveWithoutId(sauvegarde);
                    helper.assertTrue(sauvegarde.getBoolean("axion:frozen"), "le gel se sauve : " + sauvegarde);
                    AxionEntity relue = AxionEntities.ASSEMBLY.get().create(helper.getLevel());
                    relue.load(sauvegarde);
                    helper.assertTrue(ForgeAxionApi.view(relue).isFrozen(), "relue figée");
                    java.util.List<String> reponse = ParametresGameTests.commande(serveur,
                            "axion freeze " + assembly.getUUID() + " off");
                    helper.assertTrue(reponse.size() == 1 && reponse.get(0).contains("rendue"), "réponse : " + reponse);
                    CompoundTag encore = new CompoundTag();
                    assembly.saveWithoutId(encore);
                    helper.assertFalse(encore.contains("axion:frozen"), "défigée, la clé part");
                })
                .thenWaitUntil(() -> helper.assertTrue(assembly.getY() < place[0].y - 1.0, "elle retombe"))
                .thenExecute(assembly::discard)
                .thenSucceed();
    }

    /**
     * ADR-183, question K : le gel se tient par cause. L'administrateur et un mod figent la même assembly ; le mod qui
     * la rend, ou {@code setFrozen(false)}, ne lève pas le gel de l'administrateur, et la commande dit qui tient. Les
     * causes se sauvent, et une sauvegarde d'avant (un simple booléen) se relit figée par l'administrateur.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_leGelSeTientParCause(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, CAISSE, new Vec3(4.5, DESSUS_DALLE + 3.0, 4.5), DROIT);
        MinecraftServer serveur = helper.getLevel().getServer();
        Assembly api = ForgeAxionApi.view(assembly);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    ParametresGameTests.commande(serveur, "axion freeze " + assembly.getUUID());
                    api.freeze("garage:ascenseur");
                    helper.assertTrue(api.freezeCauses().equals(java.util.List.of("axion:admin", "garage:ascenseur")),
                            "les deux causes : " + api.freezeCauses());
                    api.setFrozen(false);
                    helper.assertTrue(api.isFrozen(), "setFrozen(false) ne retire que sa propre cause");
                    java.util.List<String> dit = ParametresGameTests.commande(serveur,
                            "axion freeze " + assembly.getUUID() + " causes");
                    helper.assertTrue(dit.size() == 1 && dit.get(0).contains("axion:admin")
                            && dit.get(0).contains("garage:ascenseur"), "la commande dit qui tient : " + dit);
                    CompoundTag sauvegarde = new CompoundTag();
                    assembly.saveWithoutId(sauvegarde);
                    helper.assertTrue(sauvegarde.getList("axion:freeze_causes", 8).size() == 2
                            && sauvegarde.getBoolean("axion:frozen"), "les causes se sauvent : " + sauvegarde);
                    AxionEntity relue = AxionEntities.ASSEMBLY.get().create(helper.getLevel());
                    relue.load(sauvegarde);
                    helper.assertTrue(ForgeAxionApi.view(relue).freezeCauses()
                            .equals(java.util.List.of("axion:admin", "garage:ascenseur")), "relues dans l'ordre");
                    sauvegarde.remove("axion:freeze_causes");
                    AxionEntity ancienne = AxionEntities.ASSEMBLY.get().create(helper.getLevel());
                    ancienne.load(sauvegarde);
                    helper.assertTrue(ForgeAxionApi.view(ancienne).freezeCauses().equals(java.util.List.of("axion:admin")),
                            "une sauvegarde d'avant se relit figée par l'administrateur");
                    java.util.List<String> retire = ParametresGameTests.commande(serveur,
                            "axion freeze " + assembly.getUUID() + " off");
                    helper.assertTrue(retire.size() == 1 && retire.get(0).contains("toujours figée")
                            && retire.get(0).contains("garage:ascenseur"), "le mod tient encore : " + retire);
                    helper.assertTrue(api.isFrozen(), "figée par le seul mod");
                    // CAP-39 : la cause d'un mod absent n'a que la commande pour partir.
                    java.util.List<String> inconnue = ParametresGameTests.commande(serveur,
                            "axion freeze " + assembly.getUUID() + " off garage:pont");
                    helper.assertTrue(inconnue.size() == 1 && inconnue.get(0).contains("n'est pas tenue par")
                            && inconnue.get(0).contains("garage:ascenseur") && api.isFrozen(),
                            "une cause qui ne tient pas : " + inconnue);
                    java.util.List<String> nommee = ParametresGameTests.commande(serveur,
                            "axion freeze " + assembly.getUUID() + " off garage:ascenseur");
                    helper.assertTrue(nommee.size() == 1 && nommee.get(0).contains("rendue au moteur")
                            && !api.isFrozen(), "la cause nommée part : " + nommee);
                    api.freeze("garage:ascenseur");
                    helper.assertTrue(api.unfreeze("garage:ascenseur"), "la cause était tenue");
                    helper.assertFalse(api.unfreeze("garage:ascenseur"), "plus tenue");
                    helper.assertFalse(api.isFrozen(), "plus aucune cause : libre");
                    try {
                        api.freeze("MAL FORMEE");
                        helper.fail("une cause mal formée est refusée");
                    } catch (IllegalArgumentException refusee) {
                        helper.assertTrue(api.freezeCauses().isEmpty(), "rien n'a été posé");
                    }
                })
                .thenExecute(assembly::discard)
                .thenSucceed();
    }

    /**
     * ADR-183, axe Diagnostic : {@code /axion freeze list} dit chaque figée des mondes chargés, avec les causes qui la
     * tiennent ; une assembly rendue au moteur n'y est plus.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_laListeDesFigees(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, CAISSE, new Vec3(4.5, DESSUS_DALLE + 3.0, 4.5), DROIT);
        MinecraftServer serveur = helper.getLevel().getServer();
        Assembly api = ForgeAxionApi.view(assembly);
        String uuid = assembly.getUUID().toString();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    api.freeze("garage:liste");
                    java.util.List<String> dit = ParametresGameTests.commande(serveur, "axion freeze list");
                    helper.assertTrue(!dit.isEmpty() && dit.get(0).contains("figée(s) dans les mondes chargés"),
                            "l'en-tête : " + dit);
                    helper.assertTrue(dit.stream().anyMatch(ligne -> ligne.contains(uuid)
                            && ligne.contains(CAISSE) && ligne.endsWith(": garage:liste")
                            && ligne.contains("minecraft:overworld")), "la figée et sa cause : " + dit);
                    helper.assertTrue(api.unfreeze("garage:liste"), "la cause était tenue");
                    java.util.List<String> apres = ParametresGameTests.commande(serveur, "axion freeze list");
                    helper.assertTrue(apres.stream().noneMatch(ligne -> ligne.contains(uuid)),
                            "rendue au moteur, elle n'y est plus : " + apres);
                })
                .thenExecute(assembly::discard)
                .thenSucceed();
    }

    /** {@code setKinematicTransform} mène une assembly figée à la pose demandée ; une dynamique le refuse. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_uneAssemblyFigeeSeMene(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, CAISSE, new Vec3(4.5, DESSUS_DALLE + 0.05, 4.5), DROIT);
        Vec3[] depart = new Vec3[1];
        int[] pas = new int[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    Assembly vue = ForgeAxionApi.view(assembly);
                    Transform ici = new Transform(assembly.position(), assembly.orientation(), new Vec3(1, 1, 1));
                    boolean refusee = false;
                    try {
                        vue.setKinematicTransform(ici);
                    } catch (IllegalStateException attendu) {
                        refusee = true;
                    }
                    helper.assertTrue(refusee, "une assembly dynamique ne se mène pas");
                    vue.setFrozen(true);
                    depart[0] = assembly.position();
                })
                .thenExecuteFor(20, () -> {
                    pas[0]++;
                    Vec3 but = depart[0].add(0.0, 0.1 * pas[0], 0.0);
                    ForgeAxionApi.view(assembly).setKinematicTransform(
                            new Transform(but, assembly.orientation(), new Vec3(1, 1, 1)));
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    double monte = assembly.getY() - depart[0].y;
                    helper.assertTrue(Math.abs(monte - 0.1 * pas[0]) < 0.05,
                            "menée de " + 0.1 * pas[0] + " blocs : montée de " + monte);
                    assembly.discard();
                })
                .thenSucceed();
    }

    /**
     * Un ascenseur : un mob et un objet au sol posés sur une assembly figée la suivent quand un mod la mène vers le haut,
     * puis vers le bas, puis de côté.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300)
    public static void adr183_unAscenseurMeneEmporteCeQuiSeTientDessus(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity plateau = AssembliesDeTest.poser(helper, CAISSE, new Vec3(4.5, DESSUS_DALLE, 4.5), DROIT);
        net.minecraft.world.entity.animal.Pig cochon =
                net.minecraft.world.entity.EntityType.PIG.create(helper.getLevel());
        net.minecraft.world.entity.item.ItemEntity[] caisse = new net.minecraft.world.entity.item.ItemEntity[1];
        Vec3[] depart = new Vec3[1];
        double[] ecart = new double[2];
        Vec3[] but = new Vec3[1];
        Runnable mener = () -> ForgeAxionApi.view(plateau).setKinematicTransform(
                new Transform(but[0], plateau.orientation(), new Vec3(1, 1, 1)));
        java.util.function.Consumer<String> suit = ou -> {
            double vertical = cochon.getY() - plateau.getY() - ecart[0];
            double horizontal = cochon.position().subtract(plateau.position()).horizontalDistance();
            helper.assertTrue(Math.abs(vertical) < 0.25 && horizontal < 1.0, ou + " : le cochon suit, à " + vertical
                    + " de haut et " + horizontal + " de côté ; plateau " + plateau.position() + ", cochon "
                    + cochon.position());
            double objet = caisse[0].getY() - plateau.getY() - ecart[1];
            double objetLoin = caisse[0].position().subtract(plateau.position()).horizontalDistance();
            helper.assertTrue(Math.abs(objet) < 0.25 && objetLoin < 2.5, ou + " : l'objet suit, à " + objet
                    + " de haut et " + objetLoin + " de côté ; " + caisse[0].position());
        };
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(plateau.hasPhysicalBounds() && plateau.carryPoses(0) != null,
                        "simulé"))
                .thenIdle(10)
                .thenExecute(() -> {
                    ForgeAxionApi.view(plateau).setFrozen(true);
                    cochon.setNoAi(true);
                    helper.getLevel().addFreshEntity(cochon);
                    cochon.moveTo(plateau.getX(), plateau.getY() + 2.0, plateau.getZ(), 0f, 0f);
                    cochon.move(net.minecraft.world.entity.MoverType.SELF, new Vec3(0.0, -2.0, 0.0));
                    helper.assertTrue(CarrySupports.of(cochon) != null, "le cochon repose sur lui");
                    // Au milieu, comme le cochon : à cheval sur le bord d'une pièce et le vide qui la sépare de la
                    // suivante, un déplacement de côté l'en fait tomber.
                    caisse[0] = new net.minecraft.world.entity.item.ItemEntity(helper.getLevel(), plateau.getX(),
                            plateau.getY() + 1.5, plateau.getZ(), new net.minecraft.world.item.ItemStack(
                                    net.minecraft.world.item.Items.CHEST), 0.0, 0.0, 0.0);
                    helper.getLevel().addFreshEntity(caisse[0]);
                })
                .thenIdle(25)
                .thenExecute(() -> {
                    depart[0] = plateau.position();
                    but[0] = depart[0];
                    ecart[0] = cochon.getY() - plateau.getY();
                    ecart[1] = caisse[0].getY() - plateau.getY();
                    helper.assertTrue(ecart[1] > 0.5, "l'objet repose sur lui : " + caisse[0].position());
                })
                .thenExecuteFor(30, () -> {
                    but[0] = but[0].add(0.0, 0.1, 0.0);
                    mener.run();
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertTrue(plateau.getY() - depart[0].y > 2.8, "monté : " + (plateau.getY() - depart[0].y));
                    suit.accept("en haut");
                })
                .thenExecuteFor(30, () -> {
                    but[0] = but[0].add(0.0, -0.1, 0.0);
                    mener.run();
                })
                .thenIdle(5)
                .thenExecute(() -> suit.accept("redescendu"))
                .thenExecuteFor(30, () -> {
                    but[0] = but[0].add(0.15, 0.0, 0.0);
                    mener.run();
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertTrue(plateau.getX() - depart[0].x > 4.0, "mené de côté");
                    suit.accept("de côté");
                    cochon.discard();
                    caisse[0].discard();
                    plateau.discard();
                })
                .thenSucceed();
    }

    /** Figée et immobile, une assembly n'envoie plus d'état aux joueurs (R-1663) ; menée, elle en envoie de nouveau. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_uneAssemblyFigeeImmobileNEnvoiePlusRien(GameTestHelper helper) {
        AxionEntity assembly = AssembliesDeTest.poser(helper, "axion:test/vehicule",
                new Vec3(8.0, DESSUS_DALLE + 2.0, 8.0), DROIT);
        dev.axion.forge.net.JoueurSimule[] temoin = new dev.axion.forge.net.JoueurSimule[1];
        helper.onEachTick(() -> {
            if (temoin[0] != null && temoin[0].connecte()) {
                temoin[0].tick();
            }
        });
        Vec3[] place = new Vec3[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "simulée"))
                .thenExecute(() -> {
                    temoin[0] = dev.axion.forge.net.JoueurSimule.rejoindre(helper.getLevel(), "temoin_gel",
                            helper.absoluteVec(new Vec3(4.0, DESSUS_DALLE, 4.0)));
                    ForgeAxionApi.view(assembly).setFrozen(true);
                    place[0] = assembly.position();
                })
                .thenIdle(40)
                .thenExecute(() -> temoin[0].drainRecus())
                .thenIdle(40)
                .thenExecute(() -> {
                    long recus = temoin[0].drainRecus().stream().filter(r -> r.handle() == assembly.getId()).count();
                    helper.assertTrue(recus <= 1, "immobile, rien : " + recus + " état(s) en 40 ticks");
                })
                .thenExecuteFor(10, () -> {
                    place[0] = place[0].add(0.1, 0.0, 0.0);
                    ForgeAxionApi.view(assembly).setKinematicTransform(
                            new Transform(place[0], assembly.orientation(), new Vec3(1, 1, 1)));
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    try {
                        long recus = temoin[0].drainRecus().stream().filter(r -> r.handle() == assembly.getId()).count();
                        helper.assertTrue(recus >= 5, "menée, ses états partent : " + recus);
                    } finally {
                        temoin[0].quitter();
                        assembly.discard();
                    }
                })
                .thenSucceed();
    }

    /**
     * Menée contre un mob qui se tient sur son chemin, une assembly figée le pousse devant elle (D4) ; un porte-armure,
     * que Minecraft ne tient pas pour poussable, reste à sa place, comme contre un véhicule qui roule.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr183_uneAssemblyMeneePousseUnMobSurSonChemin(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity mur = AssembliesDeTest.poser(helper, CAISSE, new Vec3(4.5, DESSUS_DALLE + 0.05, 8.5), DROIT);
        net.minecraft.world.entity.animal.Pig cochon =
                net.minecraft.world.entity.EntityType.PIG.create(helper.getLevel());
        net.minecraft.world.entity.decoration.ArmorStand mannequin =
                net.minecraft.world.entity.EntityType.ARMOR_STAND.create(helper.getLevel());
        Vec3[] but = new Vec3[1];
        double[] depart = new double[1];
        Vec3[] place = new Vec3[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(mur.hasPhysicalBounds() && mur.carryPoses(0) != null, "simulé"))
                .thenIdle(10)
                .thenExecute(() -> {
                    ForgeAxionApi.view(mur).setFrozen(true);
                    Vec3 devant = helper.absoluteVec(new Vec3(7.0, DESSUS_DALLE, 8.5));
                    cochon.setNoAi(false);
                    cochon.goalSelector.removeAllGoals(goal -> true);
                    cochon.moveTo(devant.x, devant.y, devant.z, 0f, 0f);
                    helper.getLevel().addFreshEntity(cochon);
                    Vec3 plus = helper.absoluteVec(new Vec3(9.5, DESSUS_DALLE, 8.5));
                    mannequin.moveTo(plus.x, plus.y, plus.z, 0f, 0f);
                    mannequin.setNoGravity(true);
                    helper.getLevel().addFreshEntity(mannequin);
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    but[0] = mur.position();
                    depart[0] = cochon.getX();
                    place[0] = mannequin.position();
                })
                .thenExecuteFor(40, () -> {
                    but[0] = but[0].add(0.1, 0.0, 0.0);
                    ForgeAxionApi.view(mur).setKinematicTransform(
                            new Transform(but[0], mur.orientation(), new Vec3(1, 1, 1)));
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    double pousse = cochon.getX() - depart[0];
                    helper.assertTrue(pousse > 1.0, "poussé : de " + pousse + " bloc ; mur en " + mur.position()
                            + ", cochon en " + cochon.position() + ", emprise " + mur.getBoundingBox());
                    helper.assertTrue(mannequin.position().distanceTo(place[0]) < 0.01,
                            "le porte-armure reste : " + mannequin.position() + " pour " + place[0]);
                    cochon.discard();
                    mannequin.discard();
                    mur.discard();
                })
                .thenSucceed();
    }

    /** Le conducteur d'une assembly figée reçoit, au plus une fois par seconde, la correction qui lui rend la main. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 100)
    public static void adr183_lAssemblyFigeeRendLaMainAuConducteurUneFoisParSeconde(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, CAISSE, new Vec3(4.5, DESSUS_DALLE + 0.05, 4.5), DROIT);
        dev.axion.net.CorrectionMessage.State etat = new dev.axion.net.CorrectionMessage.State(1, new byte[16]);
        helper.startSequence()
                .thenExecute(() -> {
                    ForgeAxionApi.view(assembly).setFrozen(true);
                    helper.assertTrue(assembly.releaseCorrection(1000, etat) != null, "aussitôt figée");
                    helper.assertTrue(assembly.releaseCorrection(1001, etat) == null, "pas à chaque tick");
                    helper.assertTrue(assembly.releaseCorrection(1000 + AxionEntity.SLEEPING_CORRECTION_TICKS, etat) != null,
                            "une par seconde");
                    ForgeAxionApi.view(assembly).setFrozen(false);
                    ForgeAxionApi.view(assembly).setFrozen(true);
                    helper.assertTrue(assembly.releaseCorrection(1002 + AxionEntity.SLEEPING_CORRECTION_TICKS, etat) != null,
                            "figée de nouveau, aussitôt");
                    assembly.discard();
                })
                .thenSucceed();
    }
}
