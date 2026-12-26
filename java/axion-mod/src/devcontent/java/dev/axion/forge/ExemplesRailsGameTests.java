package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.attach.AttachResult;
import dev.axion.physics.BogieReport;
import dev.axion.seat.VehicleInput;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * Les quatre exemples des véhicules sur rails (ADR-218, tranche 5, clôture ; T-521, T-522) : une rame d'une locomotive
 * à bogies moteurs et d'une voiture attelée, menée par son conducteur sur des rails de Minecraft ; un wagonnet de mine
 * et son passager qui font un tour complet du grand huit — chaîne, grande descente, boucle verticale, frein, retour
 * relancé, arrêt en gare. Chaque test a son lot : la voie est longue, et un voisin y gênerait.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class ExemplesRailsGameTests {

    private static final String LOCOMOTIVE = "axion:example/rail_locomotive";
    private static final String VOITURE = "axion:example/rail_car";
    private static final String WAGONNET = "axion:example/mine_cart";
    private static final String MODULE = "axion:example/coaster_module";

    /** Le dessus de la dalle du gabarit {@code plancher_16} : les rails y sont posés. */
    private static final int RAILS_Y = 2;

    /** Le dessus d'un rail plat : 1/16 de bloc au-dessus du bloc. */
    private static final double DESSUS_RAIL = RAILS_Y + 1.0 / 16.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    /** Le nez vers le bas de 3° : un tour de −3° autour de X (le nez est en −Z). */
    private static final float[] PENTE_GARE = {-0.02617695f, 0f, 0f, 0.99965733f};

    private ExemplesRailsGameTests() {}

    private static Assembly vue(AxionEntity entity) {
        return AxionApi.get().assemblies().byEntity(entity)
                .orElseThrow(() -> new GameTestAssertException("pas d'assembly"));
    }

    /** Force les chunks d'un rectangle du test, pour qu'aucun tronçon de la voie ne s'arrête faute de monde. */
    static List<Long> charger(GameTestHelper helper, double x0, double z0, double x1, double z1) {
        ServerLevel level = helper.getLevel();
        Vec3 a = helper.absoluteVec(new Vec3(x0, 0.0, z0));
        Vec3 b = helper.absoluteVec(new Vec3(x1, 0.0, z1));
        List<Long> chunks = new ArrayList<>();
        for (int cx = ((int) Math.floor(Math.min(a.x, b.x)) >> 4) - 1; cx <= ((int) Math.floor(Math.max(a.x, b.x)) >> 4) + 1;
                cx++) {
            for (int cz = ((int) Math.floor(Math.min(a.z, b.z)) >> 4) - 1;
                    cz <= ((int) Math.floor(Math.max(a.z, b.z)) >> 4) + 1; cz++) {
                level.setChunkForced(cx, cz, true);
                level.getChunk(cx, cz);
                chunks.add(((long) cx << 32) | (cz & 0xffffffffL));
            }
        }
        return chunks;
    }

    static void lacher(GameTestHelper helper, List<Long> chunks) {
        chunks.forEach(c -> helper.getLevel().setChunkForced((int) (c >> 32), (int) (long) c, false));
    }

    private static BogieReport bogie(AxionEntity entity, int rang) {
        List<BogieReport> rapports = entity.bogieReports();
        if (rapports.size() <= rang || rapports.get(rang) == null) {
            throw new GameTestAssertException("pas de rapport du bogie " + rang + " : " + rapports);
        }
        return rapports.get(rang);
    }

    private static boolean surLaVoie(AxionEntity entity) {
        List<BogieReport> rapports = entity.bogieReports();
        return !rapports.isEmpty() && rapports.stream().allMatch(r -> r != null && r.onTrack());
    }

    // -------------------------------------------------------------------------------------------------------------
    // La rame

    /**
     * T-521 : la locomotive et sa voiture, attelées, sur une voie de rails de Minecraft. Le conducteur pousse l'accélérateur :
     * les bogies moteurs de la locomotive tirent la rame, la voiture suit son attelage à quatre blocs (à 15 cm près), toutes
     * deux sur leurs bogies, aucun déraillé. Il tient le frein : la rame s'arrête, la voiture ne passe pas devant.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 1200, batch = "rails_rame")
    public static void t521UneLocomotiveTireSaVoitureSurSesBogiesMoteurs(GameTestHelper helper) {
        List<Long> chunks = charger(helper, 4.0, -50.0, 12.0, 20.0);
        for (int z = -45; z <= 18; z++) {
            helper.setBlock(new BlockPos(8, RAILS_Y - 1, z), Blocks.STONE);
            helper.setBlock(new BlockPos(8, RAILS_Y, z), Blocks.RAIL);
        }
        double zLoco = 10.5;
        ObservateursDeTest.declarer(helper, new Vec3(8.0, RAILS_Y + 1.0, 8.0));
        AxionEntity locomotive = AssembliesDeTest.poser(helper, LOCOMOTIVE, new Vec3(8.5, DESSUS_RAIL, zLoco), DROIT);
        AxionEntity voiture = AssembliesDeTest.poser(helper, VOITURE, new Vec3(8.5, DESSUS_RAIL, zLoco + 4.0), DROIT);
        ServerPlayer conducteur = SiegesGameTests.joueur(helper, "rame");
        VehicleInput accelere = new VehicleInput(0.75f, 0f, 0f, 0f, 0f, (byte) 0, 0);
        VehicleInput freine = new VehicleInput(0f, 1f, 0f, 0f, 0f, (byte) 0, 0);
        VehicleInput[] tenue = {null};
        double[] ecartMax = {0.0};
        double[] vitesseMax = {0.0};
        helper.onEachTick(() -> {
            if (tenue[0] != null && conducteur.getVehicle() == locomotive) {
                locomotive.receiveInput(conducteur, 0, tenue[0]);
            }
            if (tenue[0] != null && surLaVoie(locomotive) && surLaVoie(voiture)) {
                double ecart = Math.abs((voiture.getZ() - locomotive.getZ()) - 4.0);
                ecartMax[0] = Math.max(ecartMax[0], ecart);
                vitesseMax[0] = Math.max(vitesseMax[0], Math.abs(bogie(locomotive, 0).speed()));
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(locomotive.seatingKnown() && voiture.seatingKnown(), "les deux sont simulées");
                    helper.assertTrue(surLaVoie(locomotive), "la locomotive a trouvé la voie : " + locomotive.bogieReports());
                    helper.assertTrue(surLaVoie(voiture), "la voiture a trouvé la voie : " + voiture.bogieReports());
                })
                .thenExecute(() -> {
                    AttachResult attache = vue(locomotive).attachments().attach("arriere", vue(voiture), "avant", "hitch");
                    helper.assertTrue(attache.status() == AttachResult.Status.ATTACHED,
                            "l'attelage : " + attache.status() + " — " + attache.message());
                    helper.assertTrue(vue(locomotive).seat("conducteur", conducteur).seated(), "au siège du conducteur");
                    tenue[0] = accelere;
                })
                .thenWaitUntil(() -> helper.assertTrue(vitesseMax[0] > 6.0,
                        "la rame prend de la vitesse : " + vitesseMax[0] + " m/s, locomotive à "
                                + helper.relativeVec(locomotive.position())))
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(bogie(voiture, 0).speed() - bogie(locomotive, 0).speed()) < 0.6,
                            "la voiture roule comme la locomotive : " + bogie(voiture, 0).speed() + " et "
                                    + bogie(locomotive, 0).speed());
                    tenue[0] = freine;
                })
                .thenWaitUntil(() -> helper.assertTrue(Math.abs(bogie(locomotive, 0).speed()) < 0.15
                        && Math.abs(bogie(voiture, 0).speed()) < 0.15, "la rame s'arrête : " + bogie(locomotive, 0).speed()
                        + " et " + bogie(voiture, 0).speed()))
                .thenExecute(() -> {
                    tenue[0] = null;
                    conducteur.stopRiding();
                    helper.assertTrue(ecartMax[0] < 0.15, "l'attelage garde ses quatre blocs : écart maximal " + ecartMax[0]);
                    helper.assertTrue(surLaVoie(locomotive) && surLaVoie(voiture), "toujours sur la voie");
                    helper.assertTrue(locomotive.bogieReports().stream().noneMatch(BogieReport::derailed)
                            && voiture.bogieReports().stream().noneMatch(BogieReport::derailed), "aucun déraillé");
                    lacher(helper, chunks);
                })
                .thenSucceed();
    }

    /** Sauvegarde une assembly, la décharge comme un chunk le ferait, et rend sa sauvegarde. */
    private static net.minecraft.nbt.CompoundTag decharger(GameTestHelper helper, AxionEntity entite) {
        net.minecraft.nbt.CompoundTag sauvegarde = new net.minecraft.nbt.CompoundTag();
        helper.assertTrue(entite.save(sauvegarde), "sauvegarde refusée");
        entite.remove(net.minecraft.world.entity.Entity.RemovalReason.UNLOADED_TO_CHUNK);
        return sauvegarde;
    }

    /** Recharge une assembly depuis sa sauvegarde, comme son chunk revenu. */
    private static AxionEntity recharger(GameTestHelper helper, net.minecraft.nbt.CompoundTag sauvegarde) {
        net.minecraft.world.entity.Entity lue = net.minecraft.world.entity.EntityType.loadEntityRecursive(
                sauvegarde, helper.getLevel(), e -> e);
        helper.assertTrue(lue instanceof AxionEntity, "la sauvegarde ne rend pas une assembly");
        helper.assertTrue(helper.getLevel().addFreshEntity(lue), "l'assembly relue n'entre pas");
        return (AxionEntity) lue;
    }

    /**
     * T-1164 (ADR-218 D6, tranche 8) : l'inverseur de la traction se garde. Le conducteur tient le frein à l'arrêt : la
     * locomotive change de sens et recule ; il la freine (l'accélérateur, devenu frein) jusqu'à l'arrêt et descend ; la
     * locomotive est sauvegardée, déchargée, rechargée. Relue, elle porte toujours l'inverseur (`axion:bogies`, drapeau
     * {@code REVERSE} du rapport), et trois ticks d'accélérateur ne la font pas avancer : l'accélérateur y est encore son
     * frein. Une locomotive qui aurait perdu l'inverseur serait partie en avant, à 12 m/s², soit 1,8 m/s en trois ticks.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 1200, batch = "rails_inverseur")
    public static void t1164LInverseurDeLaTractionSurvitALaSauvegarde(GameTestHelper helper) {
        List<Long> chunks = charger(helper, 4.0, -50.0, 12.0, 20.0);
        for (int z = -45; z <= 18; z++) {
            helper.setBlock(new BlockPos(8, RAILS_Y - 1, z), Blocks.STONE);
            helper.setBlock(new BlockPos(8, RAILS_Y, z), Blocks.RAIL);
        }
        ObservateursDeTest.declarer(helper, new Vec3(8.0, RAILS_Y + 1.0, 8.0));
        AxionEntity locomotive = AssembliesDeTest.poser(helper, LOCOMOTIVE, new Vec3(8.5, DESSUS_RAIL, -10.5), DROIT);
        ServerPlayer conducteur = SiegesGameTests.joueur(helper, "inverseur");
        VehicleInput accelere = new VehicleInput(1f, 0f, 0f, 0f, 0f, (byte) 0, 0);
        VehicleInput freine = new VehicleInput(0f, 1f, 0f, 0f, 0f, (byte) 0, 0);
        VehicleInput[] tenue = {null};
        AxionEntity[] courante = {locomotive};
        int[] ticksTenus = {0};
        helper.onEachTick(() -> {
            if (tenue[0] != null && conducteur.getVehicle() == courante[0]) {
                courante[0].receiveInput(conducteur, 0, tenue[0]);
                ticksTenus[0]++;
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(locomotive.seatingKnown(), "la locomotive est simulée");
                    helper.assertTrue(surLaVoie(locomotive), "elle a trouvé la voie : " + locomotive.bogieReports());
                })
                .thenExecute(() -> {
                    helper.assertTrue(vue(locomotive).seat("conducteur", conducteur).seated(), "au siège du conducteur");
                    tenue[0] = freine;
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(bogie(locomotive, 0).reverse(), "le frein tenu à l'arrêt a changé le sens");
                    helper.assertTrue(bogie(locomotive, 0).speed() < -2.0,
                            "elle recule : " + bogie(locomotive, 0).speed());
                })
                .thenExecute(() -> tenue[0] = accelere)
                .thenWaitUntil(() -> helper.assertTrue(Math.abs(bogie(locomotive, 0).speed()) < 0.15,
                        "freinée par l'accélérateur : " + bogie(locomotive, 0).speed()))
                .thenExecute(() -> {
                    tenue[0] = null;
                    conducteur.stopRiding();
                    helper.assertTrue(bogie(locomotive, 0).reverse(), "toujours en marche arrière avant la sauvegarde");
                    // Le changement de dimension de Minecraft recopie l'entité (T-1213) : la copie porte l'inverseur aussi.
                    ServerLevel nether = helper.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER);
                    AxionEntity copie = AxionEntities.ASSEMBLY.get().create(nether);
                    copie.restoreFrom(locomotive);
                    helper.assertTrue(copie.saveWithoutId(new net.minecraft.nbt.CompoundTag())
                            .getCompound(AssemblyTags.BOGIES).size() == 2, "la copie de l'autre monde a perdu l'inverseur");
                    net.minecraft.nbt.CompoundTag gardee = decharger(helper, locomotive);
                    helper.assertTrue(gardee.getCompound(AssemblyTags.BOGIES).size() == 2,
                            "axion:bogies : " + gardee.get(AssemblyTags.BOGIES));
                    courante[0] = recharger(helper, gardee);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(courante[0].seatingKnown(), "la locomotive relue est simulée");
                    helper.assertTrue(surLaVoie(courante[0]), "relue, elle retrouve la voie : " + courante[0].bogieReports());
                    helper.assertTrue(bogie(courante[0], 0).reverse(), "relue, elle a gardé l'inverseur");
                })
                .thenExecute(() -> {
                    helper.assertTrue(vue(courante[0]).seat("conducteur", conducteur).seated(), "le conducteur remonte");
                    ticksTenus[0] = 0;
                    tenue[0] = accelere;
                })
                .thenWaitUntil(() -> helper.assertTrue(ticksTenus[0] >= 3, "trois ticks d'accélérateur : " + ticksTenus[0]))
                .thenExecute(() -> {
                    tenue[0] = null;
                    float vitesse = bogie(courante[0], 0).speed();
                    helper.assertTrue(Math.abs(vitesse) < 0.6, "l'accélérateur ne pousse pas la marche arrière : " + vitesse);
                    helper.assertTrue(bogie(courante[0], 0).reverse(), "toujours en marche arrière");
                    conducteur.stopRiding();
                    lacher(helper, chunks);
                })
                .thenSucceed();
    }

    // -------------------------------------------------------------------------------------------------------------
    // Le grand huit

    /**
     * T-522 : le wagonnet de mine et son passager font un tour du grand huit — tenus en gare par la variable {@code arret},
     * lâchés par elle, tirés par la chaîne jusqu'à 15 blocs, descendus, passés dans la boucle (le haut de la boucle revu
     * après la descente), freinés, relancés, et arrêtés en gare au tour suivant. Aucun bogie ne déraille, le passager ne
     * quitte pas son siège.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 6000, batch = "rails_grand_huit")
    public static void t522UnWagonnetFaitUnTourDeGrandHuitAvecSonPassager(GameTestHelper helper) {
        // La voie : x de 0 à 12, z de +6 à −90 autour de l'origine du module ; hauteur de 0 à 15.
        List<Long> chunks = charger(helper, 0.0, -95.0, 20.0, 18.0);
        ObservateursDeTest.declarer(helper, new Vec3(8.0, RAILS_Y + 1.0, 8.0));
        Vec3 origine = new Vec3(2.5, RAILS_Y, 8.0);
        AxionEntity module = AssembliesDeTest.poser(helper, MODULE, origine, DROIT);
        // La gare est de −2,5 à −5,5 en z depuis l'origine, sur une pente de 3° : à z = −4, le rail est à 0,896 bloc, incliné
        // du nez vers le bas.
        AxionEntity wagon = AssembliesDeTest.poser(helper, WAGONNET,
                new Vec3(origine.x, origine.y + 0.896, origine.z - 4.0), PENTE_GARE);
        ServerPlayer passager = SiegesGameTests.joueur(helper, "grand-huit");
        double[] hauteur = {0.0, 0.0};
        // 0 : au sol, avant la chaîne ; 1 : la cime vue ; 2 : redescendu ; 3 : le haut de la boucle vu.
        int[] etape = {0};
        double[] parcours0 = {0.0};
        String[] fautes = {null};
        helper.onEachTick(() -> {
            if (!surLaVoie(wagon) && wagon.bogieReports().stream().anyMatch(BogieReport::derailed)) {
                fautes[0] = "le wagonnet a déraillé : " + wagon.bogieReports();
            }
            if (passager.getVehicle() != wagon && etape[0] > 0 && fautes[0] == null && passager.getVehicle() == null) {
                fautes[0] = "le passager a quitté son siège";
            }
            double y = helper.relativeVec(wagon.position()).y - RAILS_Y;
            hauteur[0] = Math.max(hauteur[0], y);
            if (etape[0] == 0 && y > 14.0) {
                etape[0] = 1;
            } else if (etape[0] == 1 && y < 2.0) {
                etape[0] = 2;
            } else if (etape[0] == 2 && y > 8.0) {
                etape[0] = 3;
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(wagon.hasPhysicalBounds() && wagon.seatingKnown(), "le wagonnet est simulé");
                    helper.assertTrue(surLaVoie(wagon), "le wagonnet a trouvé la voie : " + wagon.bogieReports());
                })
                .thenExecute(() -> {
                    helper.assertTrue(vue(wagon).seat("passager", passager).seated(), "le passager s'assoit");
                    parcours0[0] = bogie(wagon, 0).travel();
                })
                .thenIdle(80)
                .thenExecute(() -> {
                    // La gare tient le wagonnet : arret vaut 1 par défaut.
                    helper.assertTrue(Math.abs(bogie(wagon, 0).speed()) < 0.1, "tenu en gare : " + bogie(wagon, 0).speed());
                    helper.assertTrue(Math.abs(bogie(wagon, 0).travel() - parcours0[0]) < 0.5, "il n'a pas bougé");
                    vue(module).variables().set("arret", 0);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(fautes[0] == null, fautes[0]);
                    helper.assertTrue(etape[0] >= 3, "étape " + etape[0] + " : hauteur maximale " + hauteur[0] + ", parcours "
                            + (bogie(wagon, 0).travel() - parcours0[0]) + ", vitesse " + bogie(wagon, 0).speed() + " — " + bogie(wagon, 0));
                })
                .thenExecute(() -> {
                    helper.assertTrue(hauteur[0] > 14.5, "la cime de la chaîne : " + hauteur[0]);
                    vue(module).variables().set("arret", 1);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(fautes[0] == null, fautes[0]);
                    double z = helper.relativeVec(wagon.position()).z - origine.z;
                    helper.assertTrue(Math.abs(bogie(wagon, 0).speed()) < 0.1 && z > -5.7 && z < -2.3,
                            "arrêté en gare : z " + z + ", vitesse " + bogie(wagon, 0).speed() + ", parcours "
                                    + (bogie(wagon, 0).travel() - parcours0[0]));
                })
                .thenExecute(() -> {
                    helper.assertTrue(bogie(wagon, 0).travel() - parcours0[0] > 230.0,
                            "un tour entier de la voie, de 241 blocs : " + (bogie(wagon, 0).travel() - parcours0[0]));
                    passager.stopRiding();
                    lacher(helper, chunks);
                })
                .thenSucceed();
    }
}
