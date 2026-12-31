package dev.axion.forge;

import dev.axion.forge.net.JoueurSimule;
import dev.axion.world.DimensionId;
import dev.axion.world.TrajectoryPlanner.Column;
import net.minecraft.gametest.framework.AfterBatch;
import net.minecraft.gametest.framework.BeforeBatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * R-646, amendement A389 : un engin sans joueur, rapide, pendant que des joueurs conduisent ailleurs dans la même dimension.
 * La génération des chunks est commune à tous : ce que le couloir d'un engin lent demande de trop, l'autre l'attend.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class EnginSansPiloteGameTests {

    /** Un lot par essai : le premier dépend de tout ce que le serveur génère. */
    static final String LOT_RAPIDE = "a389_engin_sans_pilote";
    static final String LOT_NIVEAU = "a389_niveau_du_couloir";
    static final String LOT_REDIT = "a391_vitesse_redite";
    static final String LOT_SORTIE = "a420_sortie_de_zone";
    static final String LOT_ALLURE = "a420_allure";

    private static final String VEHICULE = "axion:test/vehicule";
    private static final int DEPART_X = 40_008;
    private static final double HAUTEUR = 100.0;
    /** L'écart entre deux engins, en blocs : leurs couloirs et leurs voisins ne se touchent pas. */
    private static final int ECART = 256;
    /** Demandée ; le plafond par défaut d'une definition la ramène à 300 m/s (R-180). */
    private static final double RAPIDE = 600.0;
    private static final int TICKS = 120;
    /** Bien au-delà du pas qu'il fait avant d'être tenu (15 blocs), bien en deçà de ce qu'il fait ensuite. */
    private static final double DISTANCE = 100.0;
    /** Le niveau d'un chunk complet, sans rien de ses voisins. */
    private static final int COMPLET = 33;
    /** Les relevés de colonnes absentes à juger : assez pour voir l'axe et la marge, sur plusieurs ticks. */
    private static final int COLONNES = 40;

    private EnginSansPiloteGameTests() {}

    /**
     * À 20 ticks par seconde, comme un vrai serveur : la génération avance en temps réel. Au rythme des GameTests, 120 ticks durent de
     * une à trois secondes selon la charge, et l'essai chronométrait la machine (98,3 blocs une fois dans une suite complète).
     */
    @BeforeBatch(batch = LOT_RAPIDE)
    public static void avantRapide(ServerLevel monde) {
        RythmeDeTest.imposer();
    }

    @AfterBatch(batch = LOT_RAPIDE)
    public static void apresRapide(ServerLevel monde) {
        RythmeDeTest.rendre();
        JoueurSimule.quitterLesRestants();
    }

    @AfterBatch(batch = LOT_NIVEAU)
    public static void apresNiveau(ServerLevel monde) {
        JoueurSimule.quitterLesRestants();
    }

    /**
     * T-1278 : un engin sans joueur lancé une fois à très grande vitesse sur un terrain jamais généré, deux engins lents conduits
     * par des joueurs dans la même dimension, avance (R-646, R-649). Rouge avant A389 : 43,7 blocs en 120 ticks. Ses
     * colonnes n'arrivaient pas à temps, et la vitesse que le mod redit rompait son attente : il se perdait dans un chunk absent (A391).
     */
    @GameTest(template = "test/plancher", batch = LOT_RAPIDE, timeoutTicks = 1200)
    public static void t1278_IlAvancePendantQueDesJoueursConduisentAilleurs(GameTestHelper helper) {
        Scene scene = new Scene(helper, 160_008, 1, 2);
        helper.startSequence()
                .thenWaitUntil(scene::departPret)
                .thenExecute(() -> scene.poser("a389_rapide"))
                .thenWaitUntil(scene::simules)
                .thenExecute(scene::asseoir)
                .thenExecuteFor(20, () -> scene.conduire(0.0))
                .thenExecute(() -> {
                    helper.assertTrue(ForgeAxionApi.view(scene.engins[0]).requestTrajectoryLoading(TICKS * 2), "accordé");
                    ForgeAxionApi.view(scene.engins[0]).setLinearVelocity(new Vec3(RAPIDE, 0, 0));
                })
                .thenExecuteFor(TICKS, () -> {
                    scene.conduire(20.0);
                    // Le mod ne tient que la hauteur ; tenu, l'engin n'est pas relancé vers l'avant.
                    Vec3 vitesse = scene.engins[0].currentVelocity(false);
                    if (vitesse.x > 1.0) {
                        ForgeAxionApi.view(scene.engins[0]).setLinearVelocity(new Vec3(vitesse.x,
                                HAUTEUR - scene.engins[0].getY(), 0));
                    }
                })
                .thenExecute(() -> {
                    double fait = scene.fait(0);
                    double lents = Math.min(scene.fait(1), scene.fait(2));
                    String etat = fait + " blocs, " + scene.engins[0].currentVelocity(false);
                    org.slf4j.LoggerFactory.getLogger("axion").info("T-1278, mesure : l'engin sans joueur a fait {}", etat);
                    scene.finir();
                    helper.assertTrue(lents > 1.0, "les engins conduits roulent, sinon l'essai ne juge rien : " + lents);
                    helper.assertTrue(fait > DISTANCE, "l'engin sans joueur avance : " + etat);
                })
                .thenSucceed();
    }

    /**
     * T-1279 : la même règle, sans rien mesurer du temps. Une colonne du couloir d'un engin lent que conduit un joueur, tant que
     * son chunk n'est pas là, se demande au niveau d'un chunk complet, sans ses voisins (R-646, A389). Rouge avant : niveau 29
     * là où l'engin passera, 32 dans la marge. Ne se jugent que les colonnes au-delà de ce que la vue du joueur demande.
     */
    @GameTest(template = "test/plancher", batch = LOT_NIVEAU, timeoutTicks = 1200)
    public static void t1279_UnEnginLentNeDemandePasLesVoisinsDUnChunkAbsent(GameTestHelper helper) {
        Scene scene = new Scene(helper, 170_008, 0, 1);
        ServerLevel monde = scene.monde;
        long dimension = DimensionId.of(monde.dimension().location().toString());
        int auDela = monde.getServer().getPlayerList().getViewDistance() + 4;
        int[] jugees = new int[1];
        int[] plusPressant = {Integer.MAX_VALUE};
        helper.startSequence()
                .thenWaitUntil(scene::departPret)
                .thenExecute(() -> scene.poser("a389_niveau"))
                .thenWaitUntil(scene::simules)
                .thenExecute(scene::asseoir)
                .thenWaitUntil(() -> {
                    scene.conduire(80.0);
                    for (Column colonne : TrajectoryRuntime.current().held()) {
                        ChunkHolder porteur = monde.getChunkSource().chunkMap.getVisibleChunkIfPresent(
                                ChunkPos.asLong(colonne.x(), colonne.z()));
                        if (colonne.dimension() == dimension && porteur != null
                                && colonne.x() > scene.engins[0].chunkPosition().x + auDela
                                && monde.getChunkSource().getChunkNow(colonne.x(), colonne.z()) == null) {
                            jugees[0]++;
                            plusPressant[0] = Math.min(plusPressant[0], porteur.getTicketLevel());
                        }
                    }
                    helper.assertTrue(jugees[0] >= COLONNES, "des colonnes demandées et pas encore là, au-delà de la vue : "
                            + jugees[0]);
                })
                .thenExecute(() -> {
                    scene.finir();
                    helper.assertTrue(plusPressant[0] >= COMPLET, "le chunk seul, pas ses voisins : niveau " + plusPressant[0]);
                })
                .thenSucceed();
    }

    /**
     * T-1291 : un mod qui redit sa vitesse à chaque tick n'annule pas l'attente de R-649 (A391). Rouge avant : l'arrêt et la
     * demande du mod s'écrivaient au même endroit, la demande gagnait, l'engin entrait dans un chunk où Minecraft ne le suit pas,
     * y perdait son corps et ne demandait plus rien.
     */
    @GameTest(template = "test/plancher", batch = LOT_REDIT, timeoutTicks = 1200)
    public static void t1291_UneVitesseReditePendantLAttenteNeLaRomptPas(GameTestHelper helper) {
        Scene scene = new Scene(helper, 180_008, 1, 0);
        int[] tenus = new int[1];
        int[] perdus = new int[1];
        helper.startSequence()
                .thenWaitUntil(scene::departPret)
                .thenExecute(() -> scene.poser("a391_redit"))
                .thenWaitUntil(scene::simules)
                .thenExecuteFor(20, () -> scene.conduire(0.0))
                .thenExecute(() -> helper.assertTrue(
                        ForgeAxionApi.view(scene.engins[0]).requestTrajectoryLoading(1200), "accordé"))
                .thenWaitUntil(() -> {
                    AxionEntity engin = scene.engins[0];
                    perdus[0] += scene.monde.getEntity(engin.getId()) == engin ? 0 : 1;
                    tenus[0] += engin.currentVelocity(false).x == 0.0 ? 1 : 0;
                    ForgeAxionApi.view(engin).setLinearVelocity(new Vec3(RAPIDE, HAUTEUR - engin.getY(), 0));
                    helper.assertTrue(scene.fait(0) > DISTANCE, "il avance quand le terrain arrive : " + scene.fait(0) + " blocs, perdu "
                            + perdus[0] + " ticks");
                })
                .thenExecute(() -> {
                    scene.finir();
                    helper.assertTrue(perdus[0] == 0, "le monde l'a toujours suivi : perdu " + perdus[0] + " ticks");
                    helper.assertTrue(tenus[0] > 1, "il a attendu le terrain, sinon l'essai ne juge rien : " + tenus[0]);
                })
                .thenSucceed();
    }

    /**
     * T-1647 : un engin que rien ne fait suivre quitte la zone où le monde suit ses entités ; son corps part pendant la pose de son
     * état, et ce qu'il garde pour le suivant est cet état-là, pas celui du tick d'avant (A420, ADR-153 D3), et il ne se dit
     * plus simulé : il n'a plus de corps.
     */
    @GameTest(template = "test/plancher", batch = LOT_SORTIE, timeoutTicks = 1200)
    public static void t1647_SortiDeLaZoneSuivieIlGardeSonDernierEtat(GameTestHelper helper) {
        Scene scene = new Scene(helper, 190_008, 1, 0);
        helper.startSequence()
                .thenWaitUntil(scene::departPret)
                .thenExecute(() -> scene.poser("a420_sortie"))
                .thenWaitUntil(scene::simules)
                .thenExecute(() -> ForgeAxionApi.view(scene.engins[0]).setLinearVelocity(new Vec3(RAPIDE, 0, 0)))
                .thenWaitUntil(() -> helper.assertTrue(scene.monde.getEntity(scene.engins[0].getId()) == null,
                        "il sort de la zone suivie : " + scene.fait(0) + " blocs"))
                .thenExecute(() -> {
                    AxionEntity engin = scene.engins[0];
                    boolean simule = engin.simulated();
                    Vec3 lue = engin.currentVelocity(false);
                    float[] rapportee = engin.persistedState().linear();
                    net.minecraft.nbt.CompoundTag garde = new net.minecraft.nbt.CompoundTag();
                    engin.addAdditionalSaveData(garde);
                    float[] gardee = PersistedState.read(garde).map(PersistedState::linear).orElse(new float[3]);
                    scene.finir();
                    helper.assertTrue(rapportee[0] > 1f && rapportee[1] < 0f,
                            "lancé et en chute, sinon l'essai ne juge rien : " + java.util.Arrays.toString(rapportee));
                    helper.assertTrue(!simule && lue.equals(Vec3.ZERO), "sans corps, il n'est plus simulé : " + lue);
                    helper.assertTrue(java.util.Arrays.equals(gardee, rapportee), "le dernier état rapporté est gardé : "
                            + java.util.Arrays.toString(gardee) + ", rapporté " + java.util.Arrays.toString(rapportee));
                })
                .thenSucceed();
    }

    /**
     * T-1648 : à l'échelle 100, le couloir d'un engin à 300 m/s est celui des 3 blocs par seconde qu'il fait (A420, ADR-207 D5,
     * R-646), et non des 3 000 blocs que dix secondes à 300 m/s feraient sans échelle.
     */
    @GameTest(template = "test/plancher", batch = LOT_ALLURE, timeoutTicks = 1200)
    public static void t1648_ALEchelleSonCouloirSeCompteEnBlocs(GameTestHelper helper) {
        Scene scene = new Scene(helper, 200_008, 1, 0);
        long dimension = DimensionId.of(scene.monde.dimension().location().toString());
        int[] avance = {Integer.MIN_VALUE};
        double[] pire = {Double.POSITIVE_INFINITY};
        helper.startSequence()
                .thenWaitUntil(scene::departPret)
                .thenExecute(() -> scene.poser("a420_allure"))
                .thenWaitUntil(scene::simules)
                .thenExecute(() -> ForgeAxionApi.view(scene.engins[0]).setDistanceScale(new dev.axion.api.physics.DistanceScale(
                        100, dev.axion.api.physics.DistanceScale.Axes.HORIZONTAL, 1, 2), "axion:essai_a420"))
                .thenWaitUntil(() -> {
                    scene.conduire(0.0);
                    helper.assertTrue(scene.engins[0].distanceScale() == 100.0, "à l'échelle : " + scene.engins[0].distanceScale());
                })
                .thenExecute(() -> helper.assertTrue(
                        ForgeAxionApi.view(scene.engins[0]).requestTrajectoryLoading(TICKS * 2), "accordé"))
                .thenExecuteFor(20, () -> {
                    AxionEntity engin = scene.engins[0];
                    ForgeAxionApi.view(engin).setLinearVelocity(new Vec3(RAPIDE, HAUTEUR - engin.getY(), 0));
                })
                .thenExecuteFor(20, () -> {
                    AxionEntity engin = scene.engins[0];
                    pire[0] = Math.min(pire[0], engin.currentVelocity(false).x);
                    for (Column colonne : TrajectoryRuntime.current().held()) {
                        if (colonne.dimension() == dimension && Math.abs(colonne.z() - engin.chunkPosition().z) < 4) {
                            avance[0] = Math.max(avance[0], colonne.x() - engin.chunkPosition().x);
                        }
                    }
                    ForgeAxionApi.view(engin).setLinearVelocity(new Vec3(RAPIDE, HAUTEUR - engin.getY(), 0));
                })
                .thenExecute(() -> {
                    scene.finir();
                    helper.assertTrue(pire[0] > 100.0, "il va vite, sinon l'essai ne juge rien : " + pire[0] + " m/s");
                    // 3 blocs par seconde sur l'horizon de 10 s, plus l'emprise et la marge : trois chunks.
                    helper.assertTrue(avance[0] >= 1 && avance[0] <= 4, "le couloir va " + avance[0] + " chunks devant");
                })
                .thenSucceed();
    }

    /** Des engins côte à côte sur un terrain jamais généré : d'abord ceux sans joueur, puis ceux qu'un joueur conduit. */
    private static final class Scene {

        private final GameTestHelper helper;
        private final ServerLevel monde;
        private final int departZ;
        private final int seuls;
        private final AxionEntity[] engins;
        private final JoueurSimule[] pilotes;

        Scene(GameTestHelper helper, int departZ, int seuls, int conduits) {
            this.helper = helper;
            this.monde = helper.getLevel().getServer().getLevel(Level.OVERWORLD);
            this.departZ = departZ;
            this.seuls = seuls;
            this.engins = new AxionEntity[seuls + conduits];
            this.pilotes = new JoueurSimule[seuls + conduits];
            for (int i = 0; i < engins.length; i++) {
                monde.setChunkForced(chunk(i).x, chunk(i).z, true);
                ObservateursDeTest.declarer(monde, depart(i));
            }
        }

        private Vec3 depart(int i) {
            return new Vec3(DEPART_X, HAUTEUR, departZ + ECART * i);
        }

        private ChunkPos chunk(int i) {
            return new ChunkPos(DEPART_X >> 4, (departZ + ECART * i) >> 4);
        }

        void departPret() {
            for (int i = 0; i < engins.length; i++) {
                helper.assertTrue(monde.getChunkSource().getChunkNow(chunk(i).x, chunk(i).z) != null
                        && monde.isPositionEntityTicking(chunk(i).getWorldPosition()), "le départ est chargé : " + i);
            }
        }

        void poser(String nom) {
            for (int i = 0; i < engins.length; i++) {
                engins[i] = AssembliesDeTest.poser(monde, VEHICULE, depart(i), new float[] {0f, 0f, 0f, 1f});
                if (i >= seuls) {
                    pilotes[i] = JoueurSimule.rejoindre(monde, nom + i, depart(i));
                }
            }
        }

        void simules() {
            for (int i = 0; i < engins.length; i++) {
                if (pilotes[i] != null) {
                    pilotes[i].tick();
                }
                helper.assertTrue(engins[i].hasPhysicalBounds(), "simulé : " + i);
            }
        }

        void asseoir() {
            for (int i = seuls; i < engins.length; i++) {
                helper.assertTrue(engins[i].sit(pilotes[i].joueur(), 0), "assis au volant : " + i);
            }
        }

        /** Tient chaque engin conduit à cette vitesse, et l'engin sans joueur là où il est tant qu'il n'est pas lancé. */
        void conduire(double vitesse) {
            for (int i = vitesse > 0 ? seuls : 0; i < engins.length; i++) {
                ForgeAxionApi.view(engins[i]).setLinearVelocity(new Vec3(vitesse, 0, 0));
                if (pilotes[i] != null) {
                    pilotes[i].tick();
                }
            }
        }

        double fait(int i) {
            return engins[i].getX() - DEPART_X;
        }

        void finir() {
            for (int i = 0; i < engins.length; i++) {
                engins[i].discard();
                if (pilotes[i] != null) {
                    pilotes[i].quitter();
                }
                monde.setChunkForced(chunk(i).x, chunk(i).z, false);
            }
        }
    }
}