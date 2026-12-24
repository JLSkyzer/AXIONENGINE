package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.forge.net.JoueurSimule;
import dev.axion.physics.BogieReport;
import java.util.List;
import java.util.Locale;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * Une voiture sur rails où l'on se tient debout (ADR-218, ADR-222) : le joueur y garde sa place quand elle roule, passe un
 * aiguillage, vire et freine ; la porte s'ouvre et se ferme d'un clic sur son bouton. Le contenu vient de
 * {@code tools/assets/essai_voiture_habitee.py}.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class VoitureHabiteeGameTests {

    private static final String VOITURE = "axion:test/rails/voiture_habitee";
    private static final String VOIE = "axion:test/rails/voie_aiguillage";

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private static final double DESSUS_DALLE = 2.0;

    /** Le dessus du rail au-dessus de l'origine de la voie, la hauteur d'un bogie, puis le bogie sous la caisse. */
    private static final double CAISSE = 0.125 + 0.15 + 0.3;

    /** Le dessus du plancher au-dessus de l'origine de la caisse. */
    private static final double PLANCHER = 0.1;

    /** L'origine de la voie dans le test : le tronc part vers −Z, la branche gauche vers −X. */
    private static final Vec3 ORIGINE_VOIE = new Vec3(12.5, DESSUS_DALLE, 15.0);

    /** Le bouton qui ouvre et celui qui ferme, dans le repère de la caisse, et la hauteur de chacun. */
    private static final float BOUTON_X = 0.96f;
    private static final float BOUTON_Z = -1.2f;
    private static final float OUVRIR_Y = 1.3f;
    private static final float FERMER_Y = 1.0f;

    private VoitureHabiteeGameTests() {}

    private static boolean surLaVoie(AxionEntity voiture) {
        List<BogieReport> rapports = voiture.bogieReports();
        return rapports.size() == 2 && rapports.stream().allMatch(r -> r != null && r.onTrack());
    }

    /**
     * T-1037 : un joueur debout, immobile, dans une voiture lancée à 6 m/s passe l'aiguillage, la courbe de rayon 10 et le
     * frein sans quitter sa place : son support reste la caisse à chaque tick, et il n'y glisse pas de plus de 5 cm.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 900, batch = "voiture_habitee")
    public static void t1037UnJoueurDeboutGardeSaPlaceDansUneVoitureQuiPasseUnAiguillage(GameTestHelper helper) {
        List<Long> chunks = ExemplesRailsGameTests.charger(helper, -14.0, -14.0, 16.0, 18.0);
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE + 1.0, 8.0));
        AxionEntity voie = AssembliesDeTest.poser(helper, VOIE, ORIGINE_VOIE, DROIT);
        AxionEntity voiture = AssembliesDeTest.poser(helper, VOITURE,
                new Vec3(ORIGINE_VOIE.x, DESSUS_DALLE + CAISSE, ORIGINE_VOIE.z - 1.5), DROIT);
        JoueurSimule[] simule = new JoueurSimule[1];
        double[] place = new double[3];
        // La dérive de côté et de haut, la vitesse de pointe, les ticks jugés, les ticks sans la caisse pour support.
        double[] releve = new double[5];
        helper.onEachTick(() -> {
            if (simule[0] == null || !simule[0].connecte()) {
                return;
            }
            simule[0].tick();
            if (Double.isNaN(place[0]) || releve[4] < 0.0) {
                return;
            }
            CarrySupports.Support support = CarrySupports.of(simule[0].joueur());
            if (support == null || support.assembly() != voiture || support.body() != 0 || support.local() == null) {
                releve[4]++;
                return;
            }
            double[] ici = support.local();
            releve[0] = Math.max(releve[0], Math.hypot(ici[0] - place[0], ici[2] - place[2]));
            releve[1] = Math.max(releve[1], Math.abs(ici[1] - place[1]));
            releve[2] = Math.max(releve[2], Math.abs(voiture.bogieReports().get(0).speed()));
            releve[3]++;
        });
        place[0] = Double.NaN;
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(surLaVoie(voiture), "la voiture n'est pas sur la voie"))
                .thenExecute(() -> {
                    ForgeAxionApi.view(voie).variables().set("aiguille", 1);
                    simule[0] = JoueurSimule.rejoindre(helper.getLevel(), "debout_rails",
                            new Vec3(voiture.getX() - 0.3, voiture.getY() + PLANCHER + 0.001, voiture.getZ() + 0.6));
                    simule[0].joueur().setGameMode(GameType.SURVIVAL);
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    CarrySupports.Support support = CarrySupports.of(simule[0].joueur());
                    helper.assertTrue(support != null && support.assembly() == voiture && support.local() != null,
                            "le joueur est porté par la voiture à l'arrêt");
                    System.arraycopy(support.local(), 0, place, 0, 3);
                    ForgeAxionApi.view(voie).variables().set("depart", 1);
                })
                .thenIdle(200)
                .thenExecute(() -> {
                    String lu = String.format(Locale.ROOT, "dérive %.4f m de côté, %.4f m de haut, pointe %.2f m/s, "
                            + "%.0f ticks jugés, %.0f sans support", releve[0], releve[1], releve[2], releve[3], releve[4]);
                    com.mojang.logging.LogUtils.getLogger().info("T-1037 : {}", lu);
                    Vec3 ici = helper.relativeVec(voiture.position());
                    BogieReport bogie = voiture.bogieReports().get(0);
                    simule[0].quitter();
                    ExemplesRailsGameTests.lacher(helper, chunks);
                    helper.assertTrue(surLaVoie(voiture), "la voiture est sur ses rails");
                    helper.assertTrue(ici.x < ORIGINE_VOIE.x - 10.0 && Math.abs(ici.z - (ORIGINE_VOIE.z - 24.0)) < 0.05,
                            "elle a pris la branche gauche et passé la courbe : " + ici);
                    helper.assertTrue(Math.abs(bogie.speed()) < 0.05, "le frein l'a arrêtée : " + bogie.speed());
                    helper.assertTrue(releve[2] > 5.0, "elle roulait : " + lu);
                    helper.assertTrue(releve[4] == 0.0, "la caisse l'a porté à chaque tick : " + lu);
                    helper.assertTrue(releve[0] < 0.05 && releve[1] < 0.05, "il a gardé sa place : " + lu);
                })
                .thenSucceed();
    }

    /** Un clic du joueur, debout dans la caisse, sur un point de la caisse ; il le regarde d'abord. */
    private static InteractionResult cliquer(AxionEntity voiture, ServerPlayer joueur, Vec3 pieds, float x, float y,
            float z) {
        SiegesGameTests.viser(joueur, SiegesGameTests.duModele(voiture, (float) pieds.x, (float) pieds.y, (float) pieds.z),
                SiegesGameTests.duModele(voiture, x, y, z));
        return voiture.interact(joueur, InteractionHand.MAIN_HAND);
    }

    /**
     * T-1038 : un clic sur le bouton vert ouvre la porte, un clic sur le rouge la ferme ; un clic sur la paroi, ou le même
     * regard depuis dehors — la paroi entre le joueur et le bouton —, ne fait rien.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void t1038UnClicSurSonBoutonOuvrePuisFermeLaPorte(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE + 1.0, 8.0));
        AxionEntity voiture = AssembliesDeTest.poser(helper, VOITURE, new Vec3(8.5, DESSUS_DALLE + 0.02, 8.5), DROIT);
        Assembly vue = ForgeAxionApi.view(voiture);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "clic_porte");
        Vec3 dedans = new Vec3(-0.3, PLANCHER, -1.0);
        Vec3 dehors = new Vec3(2.2, PLANCHER, -1.0);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(voiture.hasPhysicalBounds(), "la voiture est simulée"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(cliquer(voiture, joueur, dehors, BOUTON_X, OUVRIR_Y, BOUTON_Z) != InteractionResult.CONSUME,
                            "depuis dehors, la paroi cache le bouton");
                    helper.assertTrue(cliquer(voiture, joueur, dedans, 1.0f, 1.8f, BOUTON_Z) != InteractionResult.CONSUME,
                            "la paroi ne porte aucune interaction");
                    helper.assertTrue(vue.variables().get("porte") == 0.0, "la porte n'a reçu aucun ordre");
                    helper.assertTrue(cliquer(voiture, joueur, dedans, BOUTON_X, OUVRIR_Y, BOUTON_Z) == InteractionResult.CONSUME,
                            "le bouton vert prend le clic");
                    helper.assertTrue(vue.variables().get("porte") == 1.0, "il commande l'ouverture");
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    double ouverture = vue.source("joint.coulisse.position");
                    helper.assertTrue(ouverture > 1.1, "la porte s'est ouverte : " + ouverture);
                    helper.assertTrue(cliquer(voiture, joueur, dedans, BOUTON_X, FERMER_Y, BOUTON_Z) == InteractionResult.CONSUME,
                            "le bouton rouge prend le clic");
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    double ouverture = vue.source("joint.coulisse.position");
                    helper.assertTrue(ouverture < 0.05, "la porte s'est refermée : " + ouverture);
                })
                .thenSucceed();
    }

    /** Tourne le regard d'un joueur assis vers un point de la caisse, sans le déplacer. */
    private static void regarder(AxionEntity voiture, ServerPlayer joueur, float x, float y, float z) {
        Vec3 vers = SiegesGameTests.duModele(voiture, x, y, z).subtract(joueur.getEyePosition());
        joueur.setYRot((float) Math.toDegrees(Math.atan2(-vers.x, vers.z)));
        joueur.setYHeadRot(joueur.getYRot());
        joueur.setXRot((float) -Math.toDegrees(Math.atan2(vers.y, Math.hypot(vers.x, vers.z))));
    }

    /**
     * T-1046 : assis au banc, dont la liste {@code buttons} nomme les deux boutons, un voyageur les vise et les actionne ; la
     * paroi à côté ne lui rend rien. Au strapontin, à la liste vide, le même regard ne vise rien, et le serveur refuse le clic
     * qu'un client lui enverrait quand même.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void t1046UnVoyageurAssisActionneLesBoutonsDeSonSiege(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE + 1.0, 8.0));
        AxionEntity voiture = AssembliesDeTest.poser(helper, VOITURE, new Vec3(8.5, DESSUS_DALLE + 0.02, 8.5), DROIT);
        Assembly vue = ForgeAxionApi.view(voiture);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "clic_assis");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(voiture.hasPhysicalBounds(), "la voiture est simulée"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(voiture.reseat(joueur, "strapontin"), "assis au strapontin");
                    voiture.positionRider(joueur);
                    regarder(voiture, joueur, BOUTON_X, OUVRIR_Y, BOUTON_Z);
                    helper.assertTrue(voiture.aimedSeatButton(joueur) < 0.0, "à la liste vide, le strapontin ne vise rien");
                    helper.assertTrue(voiture.interact(joueur, InteractionHand.MAIN_HAND) != InteractionResult.CONSUME
                            && vue.variables().get("porte") == 0.0, "et le serveur refuse le clic forgé");
                    helper.assertTrue(voiture.sit(joueur, 0), "du strapontin au banc");
                    voiture.positionRider(joueur);
                    regarder(voiture, joueur, 1.0f, 1.8f, BOUTON_Z);
                    helper.assertTrue(voiture.aimedSeatButton(joueur) < 0.0, "la paroi n'est pas un bouton");
                    regarder(voiture, joueur, BOUTON_X, OUVRIR_Y, BOUTON_Z);
                    double distance = voiture.aimedSeatButton(joueur);
                    helper.assertTrue(distance > 0.5 && distance < 3.0, "le bouton vert est visé, à " + distance);
                    helper.assertTrue(voiture.interact(joueur, InteractionHand.MAIN_HAND) == InteractionResult.CONSUME
                            && vue.variables().get("porte") == 1.0, "le bouton vert commande l'ouverture");
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    double ouverture = vue.source("joint.coulisse.position");
                    helper.assertTrue(ouverture > 1.1, "la porte s'est ouverte : " + ouverture);
                    regarder(voiture, joueur, BOUTON_X, FERMER_Y, BOUTON_Z);
                    helper.assertTrue(voiture.aimedSeatButton(joueur) > 0.0
                            && voiture.interact(joueur, InteractionHand.MAIN_HAND) == InteractionResult.CONSUME
                            && vue.variables().get("porte") == 0.0, "le bouton rouge commande la fermeture");
                    helper.assertTrue(joueur.getVehicle() == voiture, "il est resté assis");
                    joueur.stopRiding();
                })
                .thenSucceed();
    }

    /**
     * T-1047 : assis au banc d'une voiture lancée à 6 m/s, le même regard qu'à l'arrêt actionne le même bouton. Le clic se
     * joue comme arrive un paquet, entre deux ticks : la voiture a fait son pas, son passager n'est pas encore reposé. Dans la
     * courbe, le regard d'un client dont le retard est estimé à deux ticks près, d'un côté comme de l'autre, atteint encore
     * son bouton ; un regard plus loin que cela n'en atteint aucun.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 900, batch = "voiture_habitee")
    public static void t1047UnClicAssisTombeSurSonBoutonQuandLaVoitureRoule(GameTestHelper helper) {
        List<Long> chunks = ExemplesRailsGameTests.charger(helper, -14.0, -14.0, 16.0, 18.0);
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE + 1.0, 8.0));
        AxionEntity voie = AssembliesDeTest.poser(helper, VOIE, ORIGINE_VOIE, DROIT);
        AxionEntity voiture = AssembliesDeTest.poser(helper, VOITURE,
                new Vec3(ORIGINE_VOIE.x, DESSUS_DALLE + CAISSE, ORIGINE_VOIE.z - 1.5), DROIT);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "clic_en_marche");
        InteractionResult[] rendu = new InteractionResult[1];
        double[] vitesse = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(surLaVoie(voiture), "la voiture n'est pas sur la voie"))
                .thenIdle(20)
                .thenExecute(() -> {
                    ForgeAxionApi.view(voie).variables().set("aiguille", 1);
                    helper.assertTrue(voiture.reseat(joueur, "banc"), "assis au banc");
                    voiture.positionRider(joueur);
                    regarder(voiture, joueur, BOUTON_X, OUVRIR_Y, BOUTON_Z);
                    ForgeAxionApi.view(voie).variables().set("depart", 1);
                })
                .thenWaitUntil(() -> helper.assertTrue(voiture.bogieReports().get(0).speed() > 5.5, "la voiture roule"))
                .thenExecute(() -> {
                    var serveur = helper.getLevel().getServer();
                    serveur.tell(new net.minecraft.server.TickTask(serveur.getTickCount(), () -> {
                        vitesse[0] = voiture.bogieReports().get(0).speed();
                        rendu[0] = voiture.interact(joueur, InteractionHand.MAIN_HAND);
                    }));
                })
                .thenWaitUntil(() -> helper.assertTrue(rendu[0] != null, "le clic est joué"))
                .thenExecute(() -> {
                    double porte = ForgeAxionApi.view(voiture).variables().get("porte");
                    helper.assertTrue(vitesse[0] > 5.5, "elle roulait au clic : " + vitesse[0]);
                    helper.assertTrue(rendu[0] == InteractionResult.CONSUME && porte == 1.0,
                            "le bouton vert commande l'ouverture : " + rendu[0] + ", porte " + porte);
                })
                .thenWaitUntil(() -> helper.assertTrue(voiture.carryPoses(7) != null
                        && Math.abs(tourne(voiture, 4, 7)) > Math.toRadians(4.5), "la voiture est dans la courbe"))
                .thenExecute(() -> {
                    int retard = ServerCarry.lagOf(joueur);
                    helper.assertTrue(retard == 2, "ce joueur d'essai a deux ticks de retard estimé : " + retard);
                    InteractionResult loin = cliquerAuRetard(voiture, joueur, FERMER_Y, retard + 5);
                    helper.assertTrue(loin != InteractionResult.CONSUME, "cinq ticks d'erreur ne visent rien : " + loin);
                    InteractionResult ferme = cliquerAuRetard(voiture, joueur, FERMER_Y, retard + 2);
                    double fermee = ForgeAxionApi.view(voiture).variables().get("porte");
                    InteractionResult ouvre = cliquerAuRetard(voiture, joueur, OUVRIR_Y, retard - 2);
                    double ouverte = ForgeAxionApi.view(voiture).variables().get("porte");
                    joueur.stopRiding();
                    ExemplesRailsGameTests.lacher(helper, chunks);
                    helper.assertTrue(ferme == InteractionResult.CONSUME && fermee == 0.0,
                            "dans la courbe, deux ticks plus tard, le bouton rouge ferme : " + ferme + ", porte " + fermee);
                    helper.assertTrue(ouvre == InteractionResult.CONSUME && ouverte == 1.0,
                            "dans la courbe, deux ticks plus tôt, le bouton vert ouvre : " + ouvre + ", porte " + ouverte);
                })
                .thenSucceed();
    }

    /** {@return de combien la caisse a tourné entre deux de ses poses gardées, en radians, dans le sens du lacet du joueur} */
    private static double tourne(AxionEntity voiture, int de, int vers) {
        double ecart = cap(voiture.carryPoses(vers)) - cap(voiture.carryPoses(de));
        return Math.atan2(Math.sin(ecart), Math.cos(ecart));
    }

    private static double cap(double[] poses) {
        double[] ici = dev.axion.entity.BodyFrame.toWorld(poses, 0, new double[] {0.0, 0.0, 0.0});
        double[] devant = dev.axion.entity.BodyFrame.toWorld(poses, 0, new double[] {0.0, 0.0, 1.0});
        return Math.atan2(-(devant[0] - ici[0]), devant[2] - ici[2]);
    }

    /** Clique un bouton avec le regard d'un client qui voit la voiture telle qu'elle était il y a ce nombre de ticks. */
    private static InteractionResult cliquerAuRetard(AxionEntity voiture, ServerPlayer joueur, float y, int ticks) {
        voiture.positionRider(joueur);
        regarder(voiture, joueur, BOUTON_X, y, BOUTON_Z);
        joueur.setYRot(joueur.getYRot() + (float) Math.toDegrees(tourne(voiture, 0, ticks)));
        joueur.setYHeadRot(joueur.getYRot());
        return voiture.interact(joueur, InteractionHand.MAIN_HAND);
    }
}
