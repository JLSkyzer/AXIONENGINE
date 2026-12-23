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

    /** Le lot des vols qui coupent l'estimation du sol, rétablie à sa fin. */
    static final String SANS_SOL = "adr212_sans_sol";

    private static boolean estimationAvant = true;

    private TrajectoireGameTests() {}

    @net.minecraft.gametest.framework.BeforeBatch(batch = SANS_SOL)
    public static void avantSansSol(ServerLevel monde) {
        estimationAvant = TrajectoryRuntime.current().unloaded().estimateGround(false);
        // Ces vols jugent une avance du chargement sur le temps réel : au rythme du serveur de GameTests, qui ne dort
        // pas entre deux ticks, le chunk n'a plus que 0,2 s pour être là (RythmeDeTest, lessons du 2026-12-18).
        RythmeDeTest.imposer();
    }

    @net.minecraft.gametest.framework.AfterBatch(batch = SANS_SOL)
    public static void apresSansSol(ServerLevel monde) {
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
     * T-465 : un véhicule piloté lancé vers un terrain jamais généré y vole sans rencontrer de chunk absent ; le siège
     * quitté, plus rien n'est tenu et les tickets expirent.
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
                .thenExecute(() -> {
                    helper.assertTrue(vehicule[0].sit(pilote, 0), "assis au volant");
                    double masse = 388.0;
                    ForgeAxionApi.view(vehicule[0]).applyImpulse(new Vec3(masse * VITESSE, 0, 0), null);
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicule[0].currentVelocity(false).x > 0.8 * VITESSE,
                        "lancé : " + vehicule[0].currentVelocity(false)))
                .thenWaitUntil(() -> {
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
                .thenExecute(() -> {
                    helper.assertTrue(!absent[0], "un chunk absent sous le véhicule pendant le vol");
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
        // tenir plus loin : le bord est le premier chunk absent devant le départ, cherché quand le départ est là.
        double[] bord = new double[1];
        AxionEntity[] vehicule = new AxionEntity[1];
        long[] avant = new long[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(end.getChunkSource().getChunkNow(base.x, base.z) != null
                        && end.isPositionEntityTicking(base.getWorldPosition()), "le départ est chargé"))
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
}
