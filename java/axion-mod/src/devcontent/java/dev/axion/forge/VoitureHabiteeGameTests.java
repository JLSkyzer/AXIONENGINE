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
}
