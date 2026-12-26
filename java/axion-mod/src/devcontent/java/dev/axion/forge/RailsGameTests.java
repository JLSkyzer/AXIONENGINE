package dev.axion.forge;

import dev.axion.api.vehicle.Rail;
import dev.axion.api.vehicle.RailListener;
import dev.axion.api.vehicle.RailProvider;
import dev.axion.content.ContentRegistry.ListenerEntry;
import dev.axion.definition.VehicleExtensions.RailProviderEntry;
import dev.axion.physics.BogieReport;
import dev.axion.world.RailProviders;
import java.util.ArrayList;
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

    /**
     * T-1163 (ADR-218 D10, tranche 8) : `place()` redresse le wagonnet posé à plat sur une pente. Une montée de rails de
     * Minecraft à 45° (quatre rails montants, entre deux paliers) ; le wagonnet, l'avant vers +Z, est posé à plat au milieu
     * de la montée, puis déraillé et reposé par l'API. Avant la tranche 8, la pose ne l'alignait pas : un essieu à plus de
     * 0,06 bloc du rail déraillait aussitôt. Reposé, il est sur la voie, son dessus penché de 45° vers l'arrière de la montée.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300, batch = "rails_pente")
    public static void t1163PlaceRedresseUnWagonnetPoseAPlatSurUnePente(GameTestHelper helper) {
        net.minecraft.world.level.block.state.BlockState montant = Blocks.RAIL.defaultBlockState().setValue(
                net.minecraft.world.level.block.state.properties.BlockStateProperties.RAIL_SHAPE,
                net.minecraft.world.level.block.state.properties.RailShape.ASCENDING_SOUTH);
        for (int z = 1; z <= 4; z++) {
            helper.setBlock(new BlockPos(LIGNE_X, RAILS_Y - 1, z), Blocks.STONE);
            helper.setBlock(new BlockPos(LIGNE_X, RAILS_Y, z), Blocks.RAIL);
        }
        for (int z = 5; z <= 8; z++) {
            int y = RAILS_Y + (z - 5);
            for (int dessous = RAILS_Y - 1; dessous < y; dessous++) {
                helper.setBlock(new BlockPos(LIGNE_X, dessous, z), Blocks.STONE);
            }
            helper.setBlock(new BlockPos(LIGNE_X, y, z), montant);
        }
        for (int z = 9; z <= 14; z++) {
            for (int dessous = RAILS_Y - 1; dessous < RAILS_Y + 4; dessous++) {
                helper.setBlock(new BlockPos(LIGNE_X, dessous, z), Blocks.STONE);
            }
            helper.setBlock(new BlockPos(LIGNE_X, RAILS_Y + 4, z), Blocks.RAIL);
        }
        // Au milieu de la montée (z = 6,5 : le rail monte de 1,5 bloc depuis le palier), à plat.
        Vec3 ici = new Vec3(LIGNE_X + 0.5, RAILS_Y + 1.5 + 1.0 / 16.0 + 0.1, 6.5);
        ObservateursDeTest.declarer(helper, ici);
        AxionEntity wagon = AssembliesDeTest.poser(helper, WAGONNET, ici, VERS_LE_SUD);
        Rail[] rails = new Rail[1];
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(!wagon.bogieReports().isEmpty() && wagon.bogieReports().get(0) != null,
                            "le wagonnet n'a pas encore de rapport");
                })
                .thenExecute(() -> {
                    rails[0] = dev.axion.api.AxionApi.get().assemblies().byEntity(wagon)
                            .flatMap(dev.axion.api.assembly.Assembly::rail)
                            .orElseThrow(() -> new net.minecraft.gametest.framework.GameTestAssertException(
                                    "aucun rail à l'API"));
                    rails[0].derail();
                    rails[0].place();
                })
                .thenIdle(12)
                .thenExecute(() -> {
                    BogieReport rapport = bogie(helper, wagon);
                    helper.assertTrue(rapport.onTrack() && !rapport.derailed(),
                            "reposé et redressé, il est sur la voie : drapeaux " + rapport.flags());
                    org.joml.Vector3f haut = wagon.orientation().transform(new org.joml.Vector3f(0f, 1f, 0f));
                    helper.assertTrue(Math.abs(haut.z + Math.sqrt(0.5)) < 0.1 && Math.abs(haut.y - Math.sqrt(0.5)) < 0.1,
                            "son dessus suit la pente de 45° : " + haut);
                })
                .thenSucceed();
    }

    /**
     * T-1212 (ADR-206 D5, ADR-218 D10) : l'objet d'un véhicule utilisé sur un rail qui monte le pose sur sa voie, son dessus
     * penché de la pente, et il y reste. Avant, sa place se jugeait à plat : la marche devant lui la refusait, et à plat un
     * essieu était trop haut pour la voie.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300, batch = "rails_pente")
    public static void t1212LObjetSurUnRailMontantPoseLeVehiculeALaPente(GameTestHelper helper) {
        int ligne = LIGNE_X - 4;
        net.minecraft.world.level.block.state.BlockState montant = Blocks.RAIL.defaultBlockState().setValue(
                net.minecraft.world.level.block.state.properties.BlockStateProperties.RAIL_SHAPE,
                net.minecraft.world.level.block.state.properties.RailShape.ASCENDING_SOUTH);
        for (int z = 1; z <= 14; z++) {
            int y = RAILS_Y + Math.max(0, Math.min(z - 5, 4));
            for (int dessous = RAILS_Y - 1; dessous < y; dessous++) {
                helper.setBlock(new BlockPos(ligne, dessous, z), Blocks.STONE);
            }
            if (z >= 5 && z <= 8) {
                helper.setBlock(new BlockPos(ligne, y, z), montant);
            } else {
                helper.setBlock(new BlockPos(ligne, y, z), Blocks.RAIL);
            }
        }
        BlockPos vise = helper.absolutePos(new BlockPos(ligne, RAILS_Y + 1, 6));
        Vec3 dessus = Vec3.atBottomCenterOf(vise).add(0, 0.5, 0);
        ObservateursDeTest.declarer(helper, new Vec3(ligne + 0.5, RAILS_Y + 2.0, 6.5));
        net.minecraft.server.level.ServerPlayer joueur = net.minecraftforge.common.util.FakePlayerFactory.get(
                helper.getLevel(), new com.mojang.authlib.GameProfile(java.util.UUID.nameUUIDFromBytes(
                        "axion-rail-montant".getBytes(java.nio.charset.StandardCharsets.UTF_8)), "rail_montant"));
        joueur.moveTo(dessus.x + 2.5, dessus.y, dessus.z - 1.0, 0f, 20f);
        joueur.getAbilities().mayBuild = true;
        net.minecraft.world.item.ItemStack pile = VehicleItem.stack(WAGONNET);
        net.minecraft.world.phys.AABB autour = new net.minecraft.world.phys.AABB(vise).inflate(2.0);
        AxionEntity[] wagon = new AxionEntity[1];
        helper.startSequence()
                // La definition compile au fil des ticks : le refus « loading » se retente, tout autre échoue à la limite.
                .thenWaitUntil(() -> {
                    java.util.Optional<net.minecraft.network.chat.Component> refus = VehiclePlacing.place(
                            helper.getLevel(), joueur, pile, new net.minecraft.world.phys.BlockHitResult(dessus,
                                    net.minecraft.core.Direction.UP, vise, false));
                    helper.assertTrue(refus.isEmpty(), "refus : " + refus);
                    wagon[0] = helper.getLevel().getEntitiesOfClass(AxionEntity.class, autour).get(0);
                })
                .thenWaitUntil(() -> surLaVoie(helper, wagon[0]))
                .thenIdle(5)
                .thenExecute(() -> {
                    BogieReport rapport = bogie(helper, wagon[0]);
                    helper.assertTrue(rapport.onTrack() && !rapport.derailed(), "sur la voie : " + rapport.flags());
                    org.joml.Vector3f haut = wagon[0].orientation().transform(new org.joml.Vector3f(0f, 1f, 0f));
                    helper.assertTrue(Math.abs(haut.z + Math.sqrt(0.5)) < 0.1 && Math.abs(haut.y - Math.sqrt(0.5)) < 0.1,
                            "son dessus suit la pente de 45° : " + haut);
                    wagon[0].discard();
                })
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

    // ---- Tranche 4 : l'écouteur des bogies et la source de voie d'un mod (ADR-218 D2, D10 ; T-517, T-519) ----

    /**
     * T-519 : l'écouteur des rails voit le wagonnet de mine se poser, entrer dans la section du lanceur quand elle se met en
     * marche, en sortir, puis entrer dans le frein de la branche où l'aiguillage l'envoie.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300)
    public static void t519LEcouteurDesRailsVoitLesSectionsDuModule(GameTestHelper helper) {
        AxionEntity[] poses = poserLeModule(helper);
        AxionEntity module = poses[0];
        AxionEntity wagon = poses[1];
        List<String> journal = new ArrayList<>();
        RailListener ecouteur = new RailListener() {
            @Override
            public void placed(dev.axion.api.assembly.Assembly assembly, String bogie) {
                if (assembly.entity() == wagon) {
                    journal.add("pose " + bogie);
                }
            }

            @Override
            public void sectionEntered(dev.axion.api.assembly.Assembly assembly, String bogie, String kind) {
                if (assembly.entity() == wagon) {
                    journal.add("entre " + kind);
                }
            }

            @Override
            public void sectionLeft(dev.axion.api.assembly.Assembly assembly, String bogie, String kind) {
                if (assembly.entity() == wagon) {
                    journal.add("sort " + kind);
                }
            }
        };
        List<ListenerEntry<RailListener>> avec = new ArrayList<>(ContentListeners.railListeners());
        avec.add(new ListenerEntry<>("essai", ecouteur));
        ContentListeners.publishRails(avec);
        helper.startSequence()
                .thenWaitUntil(() -> surLaVoie(helper, wagon))
                .thenExecute(() -> {
                    vue(module).variables().set("aiguille", 1);
                    vue(module).variables().set("depart", 1);
                })
                .thenIdle(120)
                .thenExecute(() -> {
                    ContentListeners.publishRails(EcouteursDeTest.sans(ContentListeners.railListeners(), ecouteur));
                    helper.assertTrue(!journal.isEmpty() && journal.get(0).startsWith("pose "), "posé d'abord : " + journal);
                    int lanceur = journal.indexOf("entre boost");
                    int sortie = journal.indexOf("sort boost");
                    int frein = journal.indexOf("entre brake");
                    helper.assertTrue(lanceur >= 0 && sortie > lanceur && frein > sortie,
                            "le lanceur, puis le frein, dans l'ordre : " + journal);
                })
                .thenSucceed();
    }

    /**
     * T-517 : la voie qu'un mod fournit tient le wagonnet comme des rails de blocs — rendue pour la section que le monde tient,
     * suivie à la pose, sans qu'un seul bloc de rail soit posé.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300)
    public static void t517UneSourceDeVoieDUnModTientLeWagonnet(GameTestHelper helper) {
        BlockPos depart = helper.absolutePos(new BlockPos(LIGNE_X, RAILS_Y, 1));
        BlockPos fin = helper.absolutePos(new BlockPos(LIGNE_X, RAILS_Y, 14));
        double y = depart.getY() + 1.0 / 16.0;
        RailProvider cable = (dimension, minX, minY, minZ, size) -> List.of(new RailProvider.Track("ligne",
                List.of(new RailProvider.Point(depart.getX() + 0.5, y, depart.getZ() + 0.5, 0, 0, 1),
                        new RailProvider.Point(fin.getX() + 0.5, y, fin.getZ() + 0.5, 0, 0, 1)), false));
        RailProviders.publish(List.of(new RailProviderEntry("essai:cable", "essai", cable)));
        // Le monde relit la section : un bloc posé la fait rebâtir, et la source est appelée.
        helper.setBlock(new BlockPos(LIGNE_X + 3, RAILS_Y, 2), Blocks.GLASS);
        AxionEntity wagon = poser(helper, 7.5);
        helper.startSequence()
                .thenWaitUntil(() -> surLaVoie(helper, wagon))
                .thenIdle(40)
                .thenExecute(() -> {
                    BogieReport rapport = bogie(helper, wagon);
                    helper.assertTrue(rapport.onTrack(), "le bogie n'est pas sur la voie du mod : " + rapport.flags());
                    Vec3 ici = helper.relativeVec(wagon.position());
                    helper.assertTrue(Math.abs(ici.x - (LIGNE_X + 0.5)) < 0.01, "écart de côté : " + ici);
                    helper.assertTrue(Math.abs(ici.y - (RAILS_Y + 1.0 / 16.0 + 0.1)) < 0.01, "hauteur : " + ici);
                })
                .thenExecute(() -> RailProviders.publish(List.of()))
                .thenSucceed();
    }

    /**
     * T-1043 : un wagonnet roule sur la voie d'un mod, en jeu : posé en haut d'une rampe que le fournisseur rend, il la
     * descend, passe la courbe et arrive au bout, sur ses rails tout du long. Le choc du heurtoir n'est pas jugé : à 4 m/s, il
     * soulève l'essieu arrière d'un wagonnet si court de plus que son boudin.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400, batch = "rails_d_un_mod")
    public static void t1043UnWagonnetRouleSurLaVoieDUnMod(GameTestHelper helper) {
        BlockPos coin = helper.absolutePos(new BlockPos(0, RAILS_Y, 0));
        // De (4, 1) à (4, 7) en descendant d'un bloc, un quart de cercle de rayon 4 vers +X, puis tout droit jusqu'à x = 14.
        double pente = 1.0 / 6.0;
        double norme = Math.sqrt(1.0 + pente * pente);
        double bas = coin.getY() + 0.1;
        List<RailProvider.Point> points = new ArrayList<>();
        points.add(new RailProvider.Point(coin.getX() + 4.0, bas + 1.0, coin.getZ() + 1.0, 0, -pente / norme, 1 / norme));
        points.add(new RailProvider.Point(coin.getX() + 4.0, bas, coin.getZ() + 7.0, 0, 0, 1));
        points.add(new RailProvider.Point(coin.getX() + 8.0, bas, coin.getZ() + 11.0, 1, 0, 0));
        points.add(new RailProvider.Point(coin.getX() + 14.0, bas, coin.getZ() + 11.0, 1, 0, 0));
        java.util.concurrent.atomic.AtomicInteger lectures = new java.util.concurrent.atomic.AtomicInteger();
        RailProvider rampe = (dimension, minX, minY, minZ, size) -> {
            lectures.incrementAndGet();
            return List.of(new RailProvider.Track("rampe", points, false));
        };
        RailProviders.publish(List.of(new RailProviderEntry("essai:rampe", "essai", rampe)));
        // Le bloc du sol changé sous le wagonnet fait relire sa section : elle peut être tenue depuis un essai précédent.
        helper.setBlock(new BlockPos(4, RAILS_Y - 1, 2), Blocks.GLASS);
        // À un bloc du départ, la cubique est à 0,81 bloc du bas et descend de 0,205 par bloc de voie. Le wagonnet se pose dans
        // la pente : à plat, un essieu serait soulevé de 0,12 bloc, plus que son boudin (1/16), et il déraillerait.
        double demiPente = Math.asin(0.205) / 2.0;
        float[] dansLaPente = {0f, (float) Math.cos(demiPente), (float) Math.sin(demiPente), 0f};
        Vec3 ici = new Vec3(4.0, RAILS_Y + 0.1 + 0.81 + 0.1, 2.0);
        ObservateursDeTest.declarer(helper, ici);
        AxionEntity wagon = AssembliesDeTest.poser(helper, WAGONNET, ici, dansLaPente);
        double[] pointe = new double[1];
        boolean[] pose = new boolean[1];
        int[] hors = new int[1];
        Vec3[] auBout = new Vec3[1];
        helper.onEachTick(() -> {
            List<BogieReport> rapports = wagon.bogieReports();
            if (rapports.isEmpty() || rapports.get(0) == null) {
                return;
            }
            if (auBout[0] != null) {
                return;
            }
            Vec3 la = helper.relativeVec(wagon.position());
            if (la.x > 12.5) {
                auBout[0] = la;
            }
            pose[0] |= rapports.get(0).onTrack();
            hors[0] += pose[0] && !rapports.get(0).onTrack() ? 1 : 0;
            pointe[0] = Math.max(pointe[0], Math.abs(rapports.get(0).speed()));
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(pose[0], "pas encore sur la voie du mod : " + lectures.get()
                        + " lecture(s) de la source, wagonnet en " + helper.relativeVec(wagon.position()) + ", bogies "
                        + wagon.bogieReports()))
                .thenIdle(160)
                .thenExecute(() -> {
                    RailProviders.publish(List.of());
                    helper.assertTrue(auBout[0] != null, "au bout de la voie : "
                            + helper.relativeVec(wagon.position()) + ", bogies " + wagon.bogieReports());
                    helper.assertTrue(hors[0] == 0, "ticks hors de la voie du mod : " + hors[0]);
                    helper.assertTrue(pointe[0] > 3.0, "il a descendu la rampe : pointe " + pointe[0]);
                    helper.assertTrue(Math.abs(auBout[0].z - 11.0) < 0.02, "dans l'axe, passé la courbe : " + auBout[0]);
                })
                .thenSucceed();
    }
}
