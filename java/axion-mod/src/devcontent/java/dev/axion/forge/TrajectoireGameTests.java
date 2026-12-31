package dev.axion.forge;

import com.mojang.authlib.GameProfile;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.world.DimensionId;
import dev.axion.world.TrajectoryPlanner.Column;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-212 : le chargement de la trajectoire d'un véhicule piloté (CAP-35), dans l'End, loin de tout ce qui est généré,
 * où aucun joueur ni chunk d'apparition ne charge rien ; le vol sans terrain (CAP-112, R-647), le véhicule qui devance
 * le terrain (Q2, R-648) et la demande d'un mod (CAP-97).
 *
 * <p>Les vols du lot {@link #SANS_SOL} coupent l'estimation du sol (cas 3 de D6) : à 250 blocs dans l'End, le couloir
 * serait au-dessus du sol estimé et rien ne s'y chargerait, ce qu'un autre essai juge à part.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class TrajectoireGameTests {

    private static final String VEHICULE = "axion:test/vehicule";

    private static final TicketType<ChunkPos> ESSAI =
            TicketType.create("axion_essai_trajectoire", Comparator.comparingLong(ChunkPos::toLong), 40);

    /** Le départ du vol, loin de l'île centrale et de tout ce que d'autres essais chargent. */
    private static final int DEPART_X = 8008;
    private static final int DEPART_Z = 8008;
    private static final double HAUTEUR = 250.0;

    private static final double VITESSE = 25.0;
    private static final double DISTANCE = 128.0;

    /** La masse que les essais prêtent au véhicule d'essai, en kg : de quoi chiffrer une impulsion. */
    private static final double MASSE = 388.0;

    /** L'accélération de la pédale d'un conducteur, en m/s² : celle d'une voiture de sport, pas un coup de marteau. */
    private static final double ACCELERATION = 25.0;

    private static final double TICK_SECONDES = 0.05;

    /** La distance, en blocs, à laquelle le conducteur lève le pied devant un chunk pas chargé : sous celle de la garde. */
    private static final double MARGE_DE_PEDALE = 2.0;

    /** Le lot des vols qui coupent l'estimation du sol, rétablie à sa fin. */
    static final String SANS_SOL = "adr212_sans_sol";

    /** Le lot de l'essai dont le chunk est retardé : il tient les fils du serveur, il joue donc seul. */
    static final String CHUNK_EN_RETARD = "adr212_chunk_en_retard";

    private static boolean estimationAvant = true;

    private TrajectoireGameTests() {}

    @net.minecraft.gametest.framework.BeforeBatch(batch = SANS_SOL)
    public static void avantSansSol(ServerLevel monde) {
        preparerLeVol();
    }

    @net.minecraft.gametest.framework.AfterBatch(batch = SANS_SOL)
    public static void apresSansSol(ServerLevel monde) {
        rendreLeServeur();
    }

    /** Le lot des engins autonomes, estimation du sol coupée : à part, T-465 juge que plus rien n'est tenu dans l'End. */
    static final String AUTONOME = "cap97_autonome";

    @net.minecraft.gametest.framework.BeforeBatch(batch = AUTONOME)
    public static void avantAutonome(ServerLevel monde) {
        preparerLeVol();
    }

    @net.minecraft.gametest.framework.AfterBatch(batch = AUTONOME)
    public static void apresAutonome(ServerLevel monde) {
        rendreLeServeur();
    }

    /** Le lot de l'engin autonome très haut : l'estimation du sol reste en service. */
    static final String AUTONOME_HAUT = "cap97_autonome_haut";

    @net.minecraft.gametest.framework.BeforeBatch(batch = AUTONOME_HAUT)
    public static void avantAutonomeHaut(ServerLevel monde) {
        RythmeDeTest.imposer();
    }

    @net.minecraft.gametest.framework.AfterBatch(batch = AUTONOME_HAUT)
    public static void apresAutonomeHaut(ServerLevel monde) {
        RythmeDeTest.rendre();
    }

    @net.minecraft.gametest.framework.BeforeBatch(batch = CHUNK_EN_RETARD)
    public static void avantChunkEnRetard(ServerLevel monde) {
        preparerLeVol();
    }

    @net.minecraft.gametest.framework.AfterBatch(batch = CHUNK_EN_RETARD)
    public static void apresChunkEnRetard(ServerLevel monde) {
        rendreLeServeur();
    }

    private static void preparerLeVol() {
        estimationAvant = TrajectoryRuntime.current().unloaded().estimateGround(false);
        // Ces vols jugent une avance du chargement sur le temps réel : au rythme du serveur de GameTests, qui ne dort
        // pas entre deux ticks, le chunk n'a plus que 0,2 s pour être là (RythmeDeTest, lessons du 2026-12-18).
        RythmeDeTest.imposer();
    }

    private static void rendreLeServeur() {
        FilsOccupes.rendre();
        RythmeDeTest.rendre();
        TrajectoryRuntime.current().unloaded().estimateGround(estimationAvant);
    }

    /**
     * T-464 : un chunk demandé dont le ticket est posé mais qui n'est pas là se répond absent, et sa section se bâtit
     * pleine sans le faire charger (R-640) — {@code hasChunk} de Minecraft, lui, répond vrai dès le ticket.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void unTicketNeFaitPasUnChunk(GameTestHelper helper) {
        ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
        ChunkPos loin = new ChunkPos(900, -900);
        end.getChunkSource().addRegionTicket(ESSAI, loin, 0, loin);
        // Lire un statut d'avant le complet fait prendre le ticket à Minecraft sans attendre le chunk entier.
        end.getChunkSource().getChunk(loin.x, loin.z, ChunkStatus.EMPTY, true);
        helper.assertTrue(end.hasChunk(loin.x, loin.z), "le ticket fait répondre hasChunk vrai");
        helper.assertTrue(end.getChunkSource().getChunkNow(loin.x, loin.z) == null, "le chunk complet n'est pas là");

        AxionRuntime runtime = RuntimeAccess.get();
        long dimension = DimensionId.of(end.dimension().location().toString());
        ForgeWorldCollisionSource source = new ForgeWorldCollisionSource(id -> end, runtime::blockMaterials,
                runtime::physicsMaterialIndex, runtime.fluidDensities());
        helper.assertTrue(!source.available(dimension, loin.x, loin.z), "le chunk attendu n'est pas disponible");
        source.tileOf(dimension, loin.x, 4, loin.z);
        helper.assertTrue(end.getChunkSource().getChunkNow(loin.x, loin.z) == null,
                "bâtir la tuile ne fait pas charger le chunk");
        helper.succeed();
    }

    /**
     * Ce que fait un conducteur d'un engin volant, à chaque tick : il tient la consigne {@link #VITESSE} vers l'est d'une
     * accélération réaliste, et il tient son altitude. Il lève le pied devant un terrain pas encore chargé, comme son
     * pilote le fait en lisant « Le terrain devant n'est pas encore chargé » (R-648).
     *
     * <p>Un coup de marteau unique, lui, donnait la vitesse d'un coup et ne la rendait jamais : la garde de R-648 met à
     * zéro la vitesse d'un véhicule qui atteindrait un chunk pas encore là, et il restait immobile, tombant, quand le
     * chunk arrivait un tick après. Un conducteur garde le pied enfoncé : le véhicule repart dès que le terrain est là.
     * Il lève le pied devant le chunk qui manque : un conducteur qui poussait encore s'enfonçait de {@code a·dt²} par tick
     * dans la section pleine. T-465 juge ainsi que la trajectoire se charge et que le véhicule passe, pas qu'elle se
     * charge avant la première seconde de vitesse.
     */
    private static void pedale(AxionEntity vehicule, ServerLevel monde) {
        Vec3 vitesse = vehicule.currentVelocity(false);
        double dvx = 0;
        if (vitesse.x < VITESSE && libreDevant(vehicule, monde)) {
            dvx = Math.min(VITESSE - vitesse.x, ACCELERATION * TICK_SECONDES);
        }
        double dvy = -0.5 * vitesse.y;
        if (dvx != 0 || dvy != 0) {
            ForgeAxionApi.view(vehicule).applyImpulse(new Vec3(MASSE * dvx, MASSE * dvy, 0), null);
        }
    }

    /** {@return vrai si le chunk de {@link #MARGE_DE_PEDALE} blocs devant l'engin est chargé} */
    private static boolean libreDevant(AxionEntity vehicule, ServerLevel monde) {
        int devant = (int) Math.floor((vehicule.getBoundingBox().maxX + MARGE_DE_PEDALE) / 16.0);
        return monde.getChunkSource().getChunkNow(devant, vehicule.chunkPosition().z) != null;
    }

    /**
     * T-465 : un véhicule piloté, pédale enfoncée, vers un terrain jamais généré y vole sans rencontrer de chunk absent ;
     * le siège quitté, plus rien n'est tenu et les tickets expirent. Si le chunk tarde, la garde de R-648 arrête le
     * véhicule devant lui, et il repart quand le chunk est là : T-1106 le juge à part, chunk retardé exprès.
     */
    @GameTest(template = "test/plancher", batch = SANS_SOL, timeoutTicks = 600)
    public static void unVehiculePiloteChargeDevantLui(GameTestHelper helper) {
        ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
        ChunkPos base = new ChunkPos(DEPART_X >> 4, DEPART_Z >> 4);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                end.setChunkForced(base.x + dx, base.z + dz, true);
            }
        }
        for (int pas = 0; pas <= 4; pas++) {
            ObservateursDeTest.declarer(end, new Vec3(DEPART_X + 64 * pas, HAUTEUR - 60, DEPART_Z));
        }
        AxionEntity[] vehicule = new AxionEntity[1];
        ServerPlayer pilote = FakePlayerFactory.get(end, new GameProfile(
                UUID.nameUUIDFromBytes("axion-trajectoire".getBytes(StandardCharsets.UTF_8)), "trajectoire"));
        pilote.stopRiding();
        boolean[] absent = new boolean[1];
        Column[] bout = new Column[1];
        ReleveDuVol releve = new ReleveDuVol(end, new ChunkPos(base.x + 4, base.z));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(end.getChunkSource().getChunkNow(base.x, base.z) != null
                        && end.isPositionEntityTicking(base.getWorldPosition()), "le départ est chargé"))
                .thenExecute(() -> vehicule[0] = AssembliesDeTest.poser(end, VEHICULE,
                        new Vec3(DEPART_X, HAUTEUR, DEPART_Z), new float[] {0f, 0f, 0f, 1f}))
                .thenWaitUntil(() -> helper.assertTrue(vehicule[0].hasPhysicalBounds(), "le véhicule est simulé"))
                .thenExecute(() -> helper.assertTrue(vehicule[0].sit(pilote, 0), "assis au volant"))
                .thenWaitUntil(() -> {
                    pedale(vehicule[0], end);
                    helper.assertTrue(vehicule[0].currentVelocity(false).x > 0.8 * VITESSE,
                            "lancé : " + vehicule[0].currentVelocity(false));
                })
                .thenWaitUntil(() -> {
                    pedale(vehicule[0], end);
                    ChunkPos sous = vehicule[0].chunkPosition();
                    absent[0] |= end.getChunkSource().getChunkNow(sous.x, sous.z) == null;
                    Vec3 vitesse = vehicule[0].currentVelocity(false);
                    ChunkPos devant = new ChunkPos(sous.x + 1, sous.z);
                    releve.tick(vehicule[0].getX(), vitesse);
                    helper.assertTrue(vehicule[0].getX() >= DEPART_X + DISTANCE,
                            "en vol : " + vehicule[0].position() + ", " + vitesse + " ; suivi par le monde : "
                                    + (end.getEntity(vehicule[0].getId()) == vehicule[0]) + ", chunk " + sous
                                    + " entités chargées : " + end.areEntitiesLoaded(sous.toLong()) + ", chunk d'après "
                                    + devant + " là : " + (end.getChunkSource().getChunkNow(devant.x, devant.z) != null)
                                    + ", entités chargées : " + end.areEntitiesLoaded(devant.toLong()) + releve.resume());
                })
                // Le vol continue, pédale tenue, jusqu'à ce que tout ce que l'essai juge tienne au même tick : le couloir
                // qui s'allonge dépend du chargement, et un chargement lent ne doit pas faire d'un instant le verdict.
                .thenWaitUntil(() -> {
                    pedale(vehicule[0], end);
                    ChunkPos sous = vehicule[0].chunkPosition();
                    absent[0] |= end.getChunkSource().getChunkNow(sous.x, sous.z) == null;
                    helper.assertTrue(vehicule[0].currentVelocity(false).x > 0.8 * VITESSE,
                            "aucun mur n'a arrêté le vol : " + vehicule[0].currentVelocity(false));
                    // Les colonnes de cette dimension seules : un autre GameTest, en même temps, peut piloter un véhicule
                    // ailleurs (le canot d'exemple, ADR-213), et ses colonnes sont tenues aussi.
                    long fin = DimensionId.of(end.dimension().location().toString());
                    List<Column> tenues = TrajectoryRuntime.current().held().stream()
                            .filter(c -> c.dimension() == fin).toList();
                    helper.assertTrue(!tenues.isEmpty(), "des colonnes tenues");
                    bout[0] = tenues.get(tenues.size() - 1);
                    helper.assertTrue(bout[0].x() > (vehicule[0].getX() + 64) / 16,
                            "le bout du couloir est devant : " + bout[0] + " pour " + vehicule[0].position());
                    helper.assertTrue(tenues.stream().noneMatch(c -> c.x() < vehicule[0].chunkPosition().x - 2),
                            "rien derrière : " + tenues);
                })
                .thenExecute(() -> {
                    helper.assertTrue(!absent[0], "un chunk absent sous le véhicule pendant le vol");
                    pilote.stopRiding();
                })
                .thenWaitUntil(() -> helper.assertTrue(TrajectoryRuntime.current().held().stream()
                        .noneMatch(c -> c.dimension() == DimensionId.of(end.dimension().location().toString())),
                        "siège quitté, rien n'est tenu"))
                .thenWaitUntil(() -> helper.assertTrue(!end.hasChunk(bout[0].x(), bout[0].z()),
                        "le ticket a expiré : " + bout[0]))
                .thenExecute(() -> {
                    vehicule[0].discard();
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            end.setChunkForced(base.x + dx, base.z + dz, false);
                        }
                    }
                })
                .thenSucceed();
    }

    /**
     * T-1106 : le chunk que charge la trajectoire d'un véhicule piloté tarde plus que le véhicule n'en met à l'atteindre ;
     * la garde de R-648 l'arrête devant lui, sans choc, et, pédale toujours enfoncée, il repart quand le chunk est là et
     * finit son vol. Le retard est celui d'une machine lente (le runner de la CI GitHub, où T-465 a rougi par moments), mais
     * fait à coup sûr : les fils de travail du serveur, qui génèrent les chunks, sont tenus jusqu'à l'arrêt du véhicule,
     * puis rendus. Aucun délai : l'essai attend l'arrêt, puis l'arrivée du chunk.
     */
    @GameTest(template = "test/plancher", batch = CHUNK_EN_RETARD, timeoutTicks = 600)
    public static void unChunkQuiTardeArreteLeVehiculePuisIlRepart(GameTestHelper helper) {
        ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
        int departX = -8008;
        int departZ = -8008;
        ChunkPos base = new ChunkPos(departX >> 4, departZ >> 4);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                end.setChunkForced(base.x + dx, base.z + dz, true);
            }
        }
        for (int pas = 0; pas <= 4; pas++) {
            ObservateursDeTest.declarer(end, new Vec3(departX + 64 * pas, HAUTEUR - 60, departZ));
        }
        AxionEntity[] vehicule = new AxionEntity[1];
        ServerPlayer pilote = FakePlayerFactory.get(end, new GameProfile(
                UUID.nameUUIDFromBytes("axion-trajectoire-tardive".getBytes(StandardCharsets.UTF_8)), "trajectoire2"));
        pilote.stopRiding();
        boolean[] absent = new boolean[1];
        long[] avant = new long[1];
        double[] bord = new double[1];
        // Le dernier chunk complet que les chunks forcés donnent : ce qu'il y a au-delà, la trajectoire le demande.
        ChunkPos dernier = new ChunkPos(base.x + 3, base.z);
        helper.startSequence()
                .thenWaitUntil(() -> {
                    // Les fils tenus plus loin, rien ne se promeut plus : ni un chunk, ni le chargement des entités d'un
                    // chunk. Le véhicule doit donc voler dans un terrain déjà entièrement prêt, entités comprises, jusqu'à
                    // son bord (ADR-212, précision du 2026-12-18 : une entité dans un chunk sans ses entités n'est plus suivie).
                    for (int x = base.x - 1; x <= dernier.x; x++) {
                        helper.assertTrue(end.getChunkSource().getChunkNow(x, base.z) != null
                                && end.areEntitiesLoaded(ChunkPos.asLong(x, base.z)), "prêt, entités comprises : " + x);
                    }
                    helper.assertTrue(end.isPositionEntityTicking(base.getWorldPosition()), "le départ tourne");
                })
                .thenExecute(() -> {
                    int absentX = base.x + 1;
                    while (absentX < base.x + 32 && end.getChunkSource().getChunkNow(absentX, base.z) != null) {
                        absentX++;
                    }
                    bord[0] = absentX * 16.0;
                    vehicule[0] = AssembliesDeTest.poser(end, VEHICULE, new Vec3(departX, HAUTEUR, departZ),
                            new float[] {0f, 0f, 0f, 1f});
                    FilsOccupes.prendre();
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule[0].hasPhysicalBounds() && FilsOccupes.tenus(),
                        "le véhicule est simulé, les fils du serveur sont tenus"))
                .thenExecute(() -> {
                    avant[0] = arrets();
                    helper.assertTrue(vehicule[0].sit(pilote, 0), "assis au volant");
                })
                .thenWaitUntil(() -> {
                    pedale(vehicule[0], end);
                    ChunkPos sous = vehicule[0].chunkPosition();
                    absent[0] |= end.getChunkSource().getChunkNow(sous.x, sous.z) == null;
                    helper.assertTrue(arrets() > avant[0], "arrêté devant le chunk qui tarde : "
                            + vehicule[0].position() + ", " + vehicule[0].currentVelocity(false));
                })
                .thenExecute(() -> {
                    helper.assertTrue(vehicule[0].getBoundingBox().maxX <= bord[0],
                            "il n'est pas entré dans la section non prête : " + vehicule[0].getBoundingBox().maxX
                                    + " pour " + bord[0]);
                    helper.assertTrue(end.getChunkSource().getChunkNow((int) Math.floor(bord[0] / 16), base.z) == null,
                            "le chunk tarde bien : les fils du serveur le retiennent");
                    FilsOccupes.rendre();
                })
                .thenWaitUntil(() -> {
                    pedale(vehicule[0], end);
                    ChunkPos sous = vehicule[0].chunkPosition();
                    absent[0] |= end.getChunkSource().getChunkNow(sous.x, sous.z) == null;
                    helper.assertTrue(vehicule[0].getX() >= departX + DISTANCE
                            && vehicule[0].currentVelocity(false).x > 0.8 * VITESSE, "repart quand le chunk est là : "
                            + vehicule[0].position() + ", " + vehicule[0].currentVelocity(false));
                })
                .thenExecute(() -> {
                    helper.assertTrue(!absent[0], "un chunk absent sous le véhicule pendant le vol");
                    pilote.stopRiding();
                    vehicule[0].discard();
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            end.setChunkForced(base.x + dx, base.z + dz, false);
                        }
                    }
                })
                .thenSucceed();
    }

    /**
     * Les fils de travail du serveur ({@code Util.backgroundExecutor()}), tous tenus par une tâche qui attend qu'on les
     * rende : la génération des chunks et leur lumière n'avancent plus. Rien n'est attendu par le temps : la tâche
     * attend un verrou, que l'essai ouvre quand sa condition est remplie (et que la fin du lot ouvre en dernier recours).
     */
    static final class FilsOccupes {

        private static java.util.concurrent.CountDownLatch rendre = new java.util.concurrent.CountDownLatch(0);
        private static java.util.concurrent.CountDownLatch pris = new java.util.concurrent.CountDownLatch(0);

        private FilsOccupes() {}

        static synchronized void prendre() {
            java.util.concurrent.Executor fils = net.minecraft.Util.backgroundExecutor();
            int nombre = fils instanceof java.util.concurrent.ForkJoinPool pool ? pool.getParallelism()
                    : Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
            java.util.concurrent.CountDownLatch libre = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.CountDownLatch occupes = new java.util.concurrent.CountDownLatch(nombre);
            rendre = libre;
            pris = occupes;
            guetter(libre);
            for (int i = 0; i < nombre; i++) {
                fils.execute(() -> {
                    occupes.countDown();
                    try {
                        // Une borne de sûreté seulement : l'essai rend les fils bien avant.
                        libre.await(120, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (InterruptedException interrompu) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
        }

        /**
         * Dit au journal où le fil du serveur attend, s'il n'avance plus pendant que les fils sont tenus : ce qu'il attend
         * d'eux ne viendra pas avant la borne de sûreté, et l'essai échouerait sans dire pourquoi. C'est lui qui a montré
         * l'apparition des chats de Minecraft, qui lisait un chunk pas prêt (T-1199 à la CI GitHub, le 2026-12-31 ;
         * {@link MondeDesGameTests}). Il ne juge rien et ne rend rien.
         */
        private static void guetter(java.util.concurrent.CountDownLatch libre) {
            Thread serveur = Thread.currentThread();
            Thread guet = new Thread(() -> {
                try {
                    int vu = -1;
                    while (!libre.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                        net.minecraft.server.MinecraftServer enCours =
                                net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
                        if (enCours == null) {
                            return;
                        }
                        int tick = enCours.getTickCount();
                        if (tick == vu) {
                            // Trois fois : un fil qui attend rend la même pile, un fil qui tourne en rond non.
                            for (int vue = 1; vue <= 3; vue++) {
                                StringBuilder pile = new StringBuilder("le fil du serveur n'avance plus, les fils de fond étant tenus (")
                                        .append(vue).append(" sur 3, ").append(serveur.getState()).append(") :");
                                for (StackTraceElement ligne : serveur.getStackTrace()) {
                                    pile.append("\n    ").append(ligne);
                                }
                                org.slf4j.LoggerFactory.getLogger("axion.gametest").error(pile.toString());
                                Thread.sleep(250);
                            }
                            return;
                        }
                        vu = tick;
                    }
                } catch (InterruptedException interrompu) {
                    Thread.currentThread().interrupt();
                }
            }, "axion-guet-fils-occupes");
            guet.setDaemon(true);
            guet.start();
        }

        /** {@return vrai quand chaque fil du serveur a pris sa tâche} */
        static synchronized boolean tenus() {
            return pris.getCount() == 0;
        }

        static synchronized void rendre() {
            rendre.countDown();
        }
    }

    /**
     * Ce que devient, tick par tick, le premier chunk que seule la trajectoire charge. T-465 échoue par moments à la CI
     * GitHub sans se reproduire ailleurs, et son message, écrit au délai dépassé, ne dit rien des deux secondes qui
     * comptent (ADR-212, suite de la précision du 2026-12-18). Ce relevé ne juge rien : quand le véhicule est arrêté en
     * vol, il écrit une fois au journal quand le chunk a été demandé, où en est sa génération et ce que font ses fils.
     */
    private static final class ReleveDuVol {

        private final ServerLevel monde;
        private final ChunkPos premier;
        private final StringBuilder ticks = new StringBuilder();
        private long depart = -1;
        private int compte;
        private int demande = -1;
        private int arrive = -1;
        private boolean dit;

        ReleveDuVol(ServerLevel monde, ChunkPos premier) {
            this.monde = monde;
            this.premier = premier;
        }

        void tick(double x, Vec3 vitesse) {
            if (depart < 0) {
                depart = System.nanoTime();
            }
            if (dit) {
                return;
            }
            long dimension = DimensionId.of(monde.dimension().location().toString());
            int tenues = 0;
            int attendues = 0;
            for (Column colonne : TrajectoryRuntime.current().held()) {
                if (colonne.dimension() != dimension) {
                    continue;
                }
                tenues++;
                attendues += monde.getChunkSource().getChunkNow(colonne.x(), colonne.z()) == null ? 1 : 0;
                if (demande < 0 && colonne.x() == premier.x && colonne.z() == premier.z) {
                    demande = compte;
                }
            }
            if (arrive < 0 && monde.getChunkSource().getChunkNow(premier.x, premier.z) != null) {
                arrive = compte;
            }
            ticks.append(String.format(java.util.Locale.ROOT, " %d:%dms/%d/%d", compte, millis(), tenues, attendues));
            compte++;
            // La garde de R-648 impose une vitesse nulle : à l'instant de l'arrêt, le chunk est encore là où il est resté.
            if (vitesse.horizontalDistance() < 0.1) {
                dit = true;
                org.slf4j.LoggerFactory.getLogger("axion").warn("T-465 : véhicule arrêté à x = {}{} ; tick:temps/tenues/"
                        + "attendues{} ; chunks devant{} ; génération : {} ; fils{}", x, resume(), ticks, chunks(),
                        net.minecraft.Util.backgroundExecutor(), fils());
            }
        }

        private long millis() {
            return (System.nanoTime() - depart) / 1_000_000;
        }

        String resume() {
            return " ; " + premier + " demandé au tick " + demande + ", là au tick " + arrive + " du vol, sur " + compte;
        }

        /** L'état que Minecraft tient de chaque chunk autour du premier : niveau de ticket et étape atteinte. */
        private String chunks() {
            StringBuilder etats = new StringBuilder();
            for (int dx = 0; dx <= 2; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    ChunkPos ici = new ChunkPos(premier.x + dx, premier.z + dz);
                    etats.append(' ').append(ici).append(" {").append(monde.getChunkSource().getChunkDebugData(ici)
                            .replaceAll("\\u00a7.", "").replaceAll("\\s+", " ")).append('}');
                }
            }
            return etats.toString();
        }

        /** Ce que font les fils de la génération et des entrées-sorties à cet instant : le haut de leur pile. */
        private static String fils() {
            StringBuilder piles = new StringBuilder();
            Thread.getAllStackTraces().forEach((fil, pile) -> {
                if (fil.getName().startsWith("Worker-") || fil.getName().startsWith("IO-Worker-")) {
                    piles.append(' ').append(fil.getName()).append(' ').append(fil.getState()).append(" [");
                    for (int i = 0; i < Math.min(pile.length, 8); i++) {
                        piles.append(i == 0 ? "" : " < ").append(pile[i].getClassName()).append('.')
                                .append(pile[i].getMethodName());
                    }
                    piles.append(']');
                }
            });
            return piles.toString();
        }
    }

    /** {@return les arrêts devant une section non prête, comptés depuis le lancement du serveur (R-648)} */
    private static long arrets() {
        return dev.axion.diag.JavaMetrics.GLOBAL.counter(dev.axion.diag.TrajectoryMetrics.PREFIX + "unready_stops",
                "count").value();
    }

    /** {@return la tuile d'une section, lue par une source qui applique le vol sans terrain du serveur} */
    private static dev.axion.world.WorldCollisionSource.SectionTile tuile(ServerLevel level, UnloadedTerrain terrain,
            int x, int y, int z) {
        AxionRuntime runtime = RuntimeAccess.get();
        long dimension = DimensionId.of(level.dimension().location().toString());
        return new ForgeWorldCollisionSource(id -> level, runtime::blockMaterials, runtime::physicsMaterialIndex,
                runtime.fluidDensities(), () -> terrain).tileOf(dimension, x, y, z);
    }

    private static boolean vide(dev.axion.world.WorldCollisionSource.SectionTile tile) {
        return tile.collision() instanceof dev.axion.world.WorldCollisionSource.CollisionShape.Boxes boxes
                && boxes.boxes().length == 0;
    }

    /**
     * T-468 : sans son chunk, une section est vide au-dessus et au-dessous de la hauteur de construction, et dans une
     * dimension déclarée sans terrain ; pleine ailleurs. Avec son chunk, une section au-dessus de la hauteur de
     * construction est vide (le point « à vérifier » du Contexte d'ADR-212).
     */
    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void horsDeLaHauteurEtSansTerrainLeVide(GameTestHelper helper) {
        ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
        ChunkPos loin = new ChunkPos(-1200, 1200);
        helper.assertTrue(end.getChunkSource().getChunkNow(loin.x, loin.z) == null, "le chunk n'est pas là");
        AxionRuntime runtime = RuntimeAccess.get();
        UnloadedTerrain sansSol = new UnloadedTerrain(runtime.terrains()::none, false, 0);
        helper.assertTrue(vide(tuile(end, sansSol, loin.x, end.getMaxSection(), loin.z)), "au-dessus : vide");
        helper.assertTrue(vide(tuile(end, sansSol, loin.x, end.getMinSection() - 1, loin.z)), "au-dessous : vide");
        helper.assertTrue(!vide(tuile(end, sansSol, loin.x, end.getMaxSection() - 1, loin.z)), "dedans : pleine");

        String fin = end.dimension().location().toString();
        runtime.terrains().setApi(fin, dev.axion.api.physics.DimensionTerrain.Terrain.NONE);
        try {
            helper.assertTrue(vide(tuile(end, sansSol, loin.x, 4, loin.z)), "sans terrain : vide");
        } finally {
            runtime.terrains().setApi(fin, null);
        }
        helper.assertTrue(!vide(tuile(end, sansSol, loin.x, 4, loin.z)), "le terrain rendu : pleine");
        helper.assertTrue(end.getChunkSource().getChunkNow(loin.x, loin.z) == null, "rien n'a été chargé");

        // Avec son chunk : la section au-dessus de la hauteur de construction de l'essai.
        ServerLevel ici = helper.getLevel();
        net.minecraft.core.BlockPos pos = helper.absolutePos(net.minecraft.core.BlockPos.ZERO);
        helper.assertTrue(ici.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null, "chunk là");
        helper.assertTrue(vide(tuile(ici, UnloadedTerrain.SOLID, pos.getX() >> 4, ici.getMaxSection(), pos.getZ() >> 4)),
                "chunk là, au-dessus de la hauteur de construction : vide");
        helper.succeed();
    }

    /**
     * T-468 : le sol estimé par le générateur (cas 3) ne génère ni ne charge rien ; une section au-dessus du sol plus
     * la marge est vide, celle du sol pleine. Le coût d'une estimation est écrit au journal, mesuré.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void leSolEstimeNeGenereRien(GameTestHelper helper) {
        ServerLevel monde = helper.getLevel().getServer().getLevel(Level.OVERWORLD);
        AxionRuntime runtime = RuntimeAccess.get();
        UnloadedTerrain estime = new UnloadedTerrain(runtime.terrains()::none, true, 32);
        int colonnes = 0;
        for (int i = 0; i < 16; i++) {
            ChunkPos loin = new ChunkPos(40_000 + 7 * i, -40_000 - 3 * i);
            helper.assertTrue(monde.getChunkSource().getChunkNow(loin.x, loin.z) == null, "pas là : " + loin);
            int sol = -1;
            for (int y = monde.getMaxSection() - 1; y >= monde.getMinSection(); y--) {
                if (estime.section(monde, loin.x, y, loin.z) == dev.axion.world.UnloadedSections.Reason.SOLID) {
                    sol = y;
                    break;
                }
            }
            helper.assertTrue(sol >= monde.getMinSection() && sol < monde.getMaxSection() - 1,
                    "un sol estimé sous la hauteur de construction : section " + sol + " en " + loin);
            helper.assertTrue(estime.section(monde, loin.x, monde.getMaxSection() - 1, loin.z)
                    == dev.axion.world.UnloadedSections.Reason.ABOVE_GROUND, "le haut est vide : " + loin);
            helper.assertTrue(!vide(tuile(monde, estime, loin.x, monde.getMinSection(), loin.z)),
                    "le fond est plein : " + loin);
            helper.assertTrue(monde.getChunkSource().getChunkNow(loin.x, loin.z) == null
                    && !monde.hasChunk(loin.x, loin.z), "estimer ne charge ni ne génère : " + loin);
            colonnes++;
        }
        long[] cout = estime.estimates();
        org.slf4j.LoggerFactory.getLogger("axion").info("ADR-212 D6, mesure : {} colonnes estimées en {} µs, soit {} µs"
                + " par colonne (neuf points)", cout[0], cout[1] / 1000, cout[0] == 0 ? 0 : cout[1] / 1000 / cout[0]);
        helper.assertTrue(cout[0] == colonnes, "une estimation par colonne, gardée ensuite : " + cout[0]);
        helper.succeed();
    }

    /**
     * T-487 : une assembly lancée vers un chunk que rien ne fait charger s'arrête avant sa section, sans la heurter
     * (ADR-212 Q2, R-648).
     */
    @GameTest(template = "test/plancher", batch = SANS_SOL, timeoutTicks = 400)
    public static void unVehiculeQuiDevanceLeTerrainSArreteSansChoc(GameTestHelper helper) {
        ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
        int departX = -8008;
        int departZ = 8008;
        ChunkPos base = new ChunkPos(departX >> 4, departZ >> 4);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                end.setChunkForced(base.x + dx, base.z + dz, true);
            }
        }
        ObservateursDeTest.declarer(end, new Vec3(departX, HAUTEUR - 60, departZ));
        // Un chunk forcé porte ses voisins complets à deux chunks de lui (niveau 33), et d'autres tickets peuvent en
        // tenir plus loin : le bord est le premier chunk absent devant le départ, cherché quand le dernier de ces voisins
        // est là. Cherché dès le départ, il pouvait être un voisin en retard, qui arrivait avant le véhicule (A389).
        double[] bord = new double[1];
        AxionEntity[] vehicule = new AxionEntity[1];
        long[] avant = new long[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(end.getChunkSource().getChunkNow(base.x, base.z) != null
                        && end.isPositionEntityTicking(base.getWorldPosition())
                        && end.getChunkSource().getChunkNow(base.x + 3, base.z) != null, "le départ est chargé"))
                .thenExecute(() -> {
                    int absent = base.x + 1;
                    while (absent < base.x + 32 && end.getChunkSource().getChunkNow(absent, base.z) != null) {
                        absent++;
                    }
                    helper.assertTrue(end.getChunkSource().getChunkNow(absent, base.z) == null,
                            "un chunk absent devant le départ");
                    bord[0] = absent * 16.0;
                    vehicule[0] = AssembliesDeTest.poser(end, VEHICULE, new Vec3(departX, HAUTEUR, departZ),
                            new float[] {0f, 0f, 0f, 1f});
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule[0] != null && vehicule[0].hasPhysicalBounds(),
                        "le véhicule est simulé"))
                .thenExecute(() -> {
                    avant[0] = arrets();
                    ForgeAxionApi.view(vehicule[0]).applyImpulse(new Vec3(388.0 * VITESSE, 0, 0), null);
                })
                .thenWaitUntil(() -> helper.assertTrue(arrets() > avant[0], "arrêté devant le terrain : "
                        + vehicule[0].position() + ", " + vehicule[0].currentVelocity(false)))
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(vehicule[0].getBoundingBox().maxX <= bord[0],
                            "il n'est pas entré dans la section non prête : " + vehicule[0].getBoundingBox().maxX
                                    + " pour " + bord[0]);
                    helper.assertTrue(Math.abs(vehicule[0].currentVelocity(false).x) < 1.0,
                            "il ne roule plus vers elle : " + vehicule[0].currentVelocity(false));
                    vehicule[0].discard();
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            end.setChunkForced(base.x + dx, base.z + dz, false);
                        }
                    }
                })
                .thenSucceed();
    }

    /**
     * T-488 : un mod demande le chargement de la trajectoire d'une assembly sans pilote (CAP-97, ADR-212 Q3) ; la
     * demande retirée, plus rien n'est tenu pour elle.
     */
    @GameTest(template = "test/plancher", batch = SANS_SOL, timeoutTicks = 300)
    public static void unModDemandeLeChargementDUnEnginSansPilote(GameTestHelper helper) {
        ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
        int departX = 8008;
        int departZ = -8008;
        ChunkPos base = new ChunkPos(departX >> 4, departZ >> 4);
        end.setChunkForced(base.x, base.z, true);
        ObservateursDeTest.declarer(end, new Vec3(departX, HAUTEUR - 60, departZ));
        AxionEntity[] engin = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(end.getChunkSource().getChunkNow(base.x, base.z) != null
                        && end.isPositionEntityTicking(base.getWorldPosition()), "le départ est chargé"))
                .thenExecute(() -> engin[0] = AssembliesDeTest.poser(end, VEHICULE,
                        new Vec3(departX + 8, HAUTEUR, departZ + 8), new float[] {0f, 0f, 0f, 1f}))
                .thenWaitUntil(() -> helper.assertTrue(engin[0] != null && engin[0].hasPhysicalBounds(),
                        "l'engin est simulé"))
                .thenExecute(() -> {
                    helper.assertTrue(TrajectoryRuntime.current().report(engin[0].getUUID()) == null,
                            "sans pilote ni demande, rien");
                    dev.axion.api.assembly.Assembly vue = ForgeAxionApi.view(engin[0]);
                    try {
                        vue.requestTrajectoryLoading(0);
                        helper.fail("0 tick est refusé");
                    } catch (IllegalArgumentException attendu) {
                        // Hors bornes : refusé.
                    }
                    helper.assertTrue(vue.requestTrajectoryLoading(200), "le serveur l'accorde");
                })
                .thenWaitUntil(() -> {
                    dev.axion.world.TrajectoryPlanner.Report vu = TrajectoryRuntime.current().report(engin[0].getUUID());
                    helper.assertTrue(vu != null && vu.held() > 0, "ses colonnes sont tenues : " + vu);
                })
                .thenExecute(() -> ForgeAxionApi.view(engin[0]).cancelTrajectoryLoading())
                .thenWaitUntil(() -> helper.assertTrue(TrajectoryRuntime.current().report(engin[0].getUUID()) == null,
                        "la demande retirée, rien"))
                .thenExecute(() -> {
                    engin[0].discard();
                    end.setChunkForced(base.x, base.z, false);
                })
                .thenSucceed();
    }

    /**
     * T-1311 (CAP-130, ADR-233, R-649) : un engin lancé vers un chunk que le monde ne suit pas lit, par {@code terrainAhead}, la
     * distance qui le sépare du bord de ce chunk : celle que l'essai mesure à part, chunk par chunk, par les lectures mêmes de
     * Minecraft (chunk complet, entités chargées). Un horizon plus court dit que tout est prêt ; un engin immobile n'a rien devant
     * lui ; la lecture ne retient ni ne ralentit rien. Écrit sans avoir été joué : la recette de M6 le fait.
     */
    @GameTest(template = "test/plancher", batch = SANS_SOL, timeoutTicks = 400)
    public static void unEnginLitJusquOuLeTerrainEstPret(GameTestHelper helper) {
        ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
        int departX = -8008;
        int departZ = -8008;
        ChunkPos base = new ChunkPos(departX >> 4, departZ >> 4);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                end.setChunkForced(base.x + dx, base.z + dz, true);
            }
        }
        ObservateursDeTest.declarer(end, new Vec3(departX, HAUTEUR - 60, departZ));
        AxionEntity[] engin = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(end.getChunkSource().getChunkNow(base.x, base.z) != null
                        && end.isPositionEntityTicking(base.getWorldPosition())
                        && end.getChunkSource().getChunkNow(base.x + 3, base.z) != null, "le départ est chargé"))
                .thenExecute(() -> engin[0] = AssembliesDeTest.poser(end, VEHICULE,
                        new Vec3(departX, HAUTEUR, departZ), new float[] {0f, 0f, 0f, 1f}))
                .thenWaitUntil(() -> helper.assertTrue(engin[0] != null && engin[0].hasPhysicalBounds(),
                        "l'engin est simulé"))
                .thenExecute(() -> {
                    dev.axion.api.assembly.Assembly vue = ForgeAxionApi.view(engin[0]);
                    dev.axion.api.assembly.TerrainAhead immobile = vue.terrainAhead(200);
                    helper.assertTrue(immobile.ready() && immobile.distance() == 200,
                            "immobile, rien devant lui : " + immobile);
                    for (double refuse : new double[] {0, -1, Double.NaN, dev.axion.api.assembly.Assembly.MAX_TERRAIN_HORIZON + 1}) {
                        try {
                            vue.terrainAhead(refuse);
                            helper.fail("l'horizon " + refuse + " est refusé");
                        } catch (IllegalArgumentException attendu) {
                            // Hors du domaine : refusé.
                        }
                    }
                    vue.applyImpulse(new Vec3(MASSE * VITESSE, 0, 0), null);
                })
                .thenWaitUntil(() -> helper.assertTrue(engin[0].currentVelocity(false).x > 5.0,
                        "il roule vers l'est : " + engin[0].currentVelocity(false)))
                .thenExecute(() -> {
                    // Le chunk non suivi le plus proche devant lui, cherché sans la garde : les lectures de Minecraft seules.
                    AxionEntity vehicule = engin[0];
                    dev.axion.api.assembly.Assembly vue = ForgeAxionApi.view(vehicule);
                    double x = vehicule.getX();
                    int suivant = (int) Math.floor(x) >> 4;
                    do {
                        suivant++;
                    } while (suivant < base.x + 64 && end.getChunkSource().getChunkNow(suivant, base.z) != null
                            && end.areEntitiesLoaded(ChunkPos.asLong(suivant, base.z)));
                    double attendu = suivant * 16.0 - x;
                    dev.axion.api.assembly.TerrainAhead loin = vue.terrainAhead(1000);
                    helper.assertTrue(!loin.ready() && Math.abs(loin.distance() - attendu) < 1e-6,
                            "la distance est celle du bord du chunk non suivi : " + loin + " pour " + attendu);
                    dev.axion.api.assembly.TerrainAhead court = vue.terrainAhead(attendu - 1.0);
                    helper.assertTrue(court.ready() && court.distance() == attendu - 1.0,
                            "un horizon avant le bord : tout est prêt, " + court);
                    dev.axion.api.assembly.TerrainAhead juste = vue.terrainAhead(attendu + 1.0);
                    helper.assertTrue(!juste.ready() && Math.abs(juste.distance() - attendu) < 1e-6,
                            "un horizon au-delà du bord : le bord, " + juste);
                    helper.assertTrue(vue.speedLimit().causes().isEmpty(), "la lecture ne force aucune vitesse");
                })
                .thenExecute(() -> {
                    engin[0].discard();
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            end.setChunkForced(base.x + dx, base.z + dz, false);
                        }
                    }
                })
                .thenSucceed();
    }

    /** La route d'un engin autonome, en blocs : bien au-delà du rayon de simulation d'un observateur resté au départ. */
    private static final double ROUTE_AUTONOME = 400.0;

    /**
     * T-1215 (CAP-97, R-612) : un engin sans joueur, dont un mod fait charger la trajectoire, vole 400 blocs de terrain jamais
     * généré ; aucun joueur dans le monde, un observateur resté au départ. Lancé une fois, il garde son élan : il est son
     * propre observateur. Avant, son corps s'endormait à 128 blocs du départ, sa route chargée devant lui.
     */
    @GameTest(template = "test/plancher", batch = AUTONOME, timeoutTicks = 1200)
    public static void t1215UnEnginAutonomeQuitteLaZoneDesJoueurs(GameTestHelper helper) {
        volAutonome(helper, 12_008, HAUTEUR);
    }

    /**
     * T-1216 (CAP-97, R-649) : le même vol au-dessus du sol estimé, où une section sans chunk est vide (R-647). Avant, aucune
     * colonne n'était demandée, et R-649 tenait l'engin sans fin devant un chunk que rien ne chargerait.
     */
    @GameTest(template = "test/plancher", batch = AUTONOME_HAUT, timeoutTicks = 1200)
    public static void t1216UnEnginAutonomeVoleTresHautSansJoueur(GameTestHelper helper) {
        volAutonome(helper, 16_008, HAUTEUR);
    }

    /**
     * T-1217 (CAP-97) : un véhicule qui <em>roule</em> sans joueur, conduit une seule fois par un mod
     * ({@code VehicleControl.drive}), quitte la zone des joueurs et continue, sur 400 blocs de sol neuf.
     */
    @GameTest(template = "test/plancher", batch = AUTONOME, timeoutTicks = 1200)
    public static void t1217UnVehiculeAutonomeRouleSansJoueur(GameTestHelper helper) {
        ServerLevel monde = helper.getLevel().getServer().getLevel(Level.OVERWORLD);
        Vec3 depart = new Vec3(DEPART_X, -59.7, 20_008);
        ChunkPos base = new ChunkPos(net.minecraft.core.BlockPos.containing(depart));
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                monde.setChunkForced(base.x + dx, base.z + dz, true);
            }
        }
        ObservateursDeTest.declarer(monde, depart);
        AxionEntity[] engin = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(monde.getChunkSource().getChunkNow(base.x, base.z) != null
                        && monde.isPositionEntityTicking(base.getWorldPosition()), "le départ est chargé"))
                .thenExecute(() -> engin[0] = AssembliesDeTest.poser(monde, "axion:example/buggy", depart,
                        new float[] {0f, 0f, 0f, 1f}))
                .thenWaitUntil(() -> helper.assertTrue(engin[0].hasPhysicalBounds(), "l'engin est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    dev.axion.api.assembly.Assembly vue = ForgeAxionApi.view(engin[0]);
                    helper.assertTrue(vue.requestTrajectoryLoading(1200), "accordé");
                    vue.variables().set("contact", 1);
                    vue.vehicle().orElseThrow().drive(new dev.axion.api.vehicle.DriverInput(0.6, 0, 0, 0, 0, 1));
                })
                .thenWaitUntil(() -> helper.assertTrue(depart.z - engin[0].getZ() >= ROUTE_AUTONOME, "à "
                        + (depart.z - engin[0].getZ()) + " blocs du départ, " + engin[0].position() + ", "
                        + engin[0].currentVelocity(false) + ", colonnes : "
                        + TrajectoryRuntime.current().report(engin[0].getUUID())))
                .thenExecute(() -> {
                    engin[0].discard();
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            monde.setChunkForced(base.x + dx, base.z + dz, false);
                        }
                    }
                })
                .thenSucceed();
    }

    private static void volAutonome(GameTestHelper helper, int departZ, double hauteur) {
        ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
        ChunkPos base = new ChunkPos(DEPART_X >> 4, departZ >> 4);
        end.setChunkForced(base.x, base.z, true);
        ObservateursDeTest.declarer(end, new Vec3(DEPART_X, hauteur, departZ));
        AxionEntity[] engin = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(end.getChunkSource().getChunkNow(base.x, base.z) != null
                        && end.isPositionEntityTicking(base.getWorldPosition()), "le départ est chargé"))
                .thenExecute(() -> engin[0] = AssembliesDeTest.poser(end, VEHICULE,
                        new Vec3(DEPART_X, hauteur, departZ), new float[] {0f, 0f, 0f, 1f}))
                .thenWaitUntil(() -> helper.assertTrue(engin[0].hasPhysicalBounds(), "l'engin est simulé"))
                .thenExecute(() -> {
                    helper.assertTrue(ForgeAxionApi.view(engin[0]).requestTrajectoryLoading(1200), "accordé");
                    ForgeAxionApi.view(engin[0]).setLinearVelocity(new Vec3(VITESSE, 0, 0));
                })
                .thenWaitUntil(() -> {
                    // Le mod ne tient que la hauteur ; un engin endormi ou tenu n'est pas relancé vers l'avant.
                    Vec3 vitesse = engin[0].currentVelocity(false);
                    if (vitesse.x > 1.0) {
                        ForgeAxionApi.view(engin[0]).applyImpulse(new Vec3(0, MASSE * (-0.5 * vitesse.y
                                + 0.5 * (hauteur - engin[0].getY())), 0), null);
                    }
                    helper.assertTrue(engin[0].getX() - DEPART_X >= ROUTE_AUTONOME, "à "
                            + (engin[0].getX() - DEPART_X) + " blocs du départ, " + vitesse + " ; suivi par le monde : "
                            + (end.getEntity(engin[0].getUUID()) == engin[0]) + ", retiré : "
                            + engin[0].getRemovalReason() + ", colonnes : "
                            + TrajectoryRuntime.current().report(engin[0].getUUID()));
                })
                .thenExecute(() -> {
                    helper.assertTrue(end.players().isEmpty(), "aucun joueur dans le monde");
                    engin[0].discard();
                    end.setChunkForced(base.x, base.z, false);
                })
                .thenSucceed();
    }
}
