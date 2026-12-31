package dev.axion.forge;

import java.util.Comparator;
import net.minecraft.gametest.framework.AfterBatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/** Le fluide se lit sans attendre un chunk (R-2289) : par la sonde d'ADR-213 D7, et au tick d'une assembly. */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class SondeDuFluideGameTests {

    /** Un chunk qu'aucun essai n'approche. */
    private static final int CHUNK_X = -5_000;
    private static final int CHUNK_Z = 5_000;

    private static final TicketType<ChunkPos> BILLET =
            TicketType.create("axion_essai_fluide", Comparator.comparingLong(ChunkPos::toLong));
    private static final ChunkPos LA = new ChunkPos(CHUNK_X, CHUNK_Z + 100);
    private static final ChunkPos EN_ROUTE = new ChunkPos(LA.x + 3, LA.z);
    private static Allonge allonge;

    private SondeDuFluideGameTests() {}

    /**
     * T-1765 (R-2289) : la sonde ne charge jamais un chunk ; sans lui, il n'y a pas de fluide, comme dans les tuiles. Avant, une
     * hélice qui dépassait sur un chunk pas prêt arrêtait le serveur le temps de le générer.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void t1765_LaSondeNeChargePasDeChunk(GameTestHelper helper) {
        ServerLevel monde = helper.getLevel();
        helper.assertTrue(monde.getChunkSource().getChunkNow(CHUNK_X, CHUNK_Z) == null, "le chunk n'est pas là au départ");
        LevelFluidProbe sonde = new LevelFluidProbe(monde, null);
        double x = CHUNK_X * 16.0 + 8.0;
        double z = CHUNK_Z * 16.0 + 8.0;
        double lu = sonde.depth(x, 0.0, z) + sonde.density(x, 0.0, z) + sonde.immersion(x, 0.0, z, 2.0);
        helper.assertTrue(monde.getChunkSource().getChunkNow(CHUNK_X, CHUNK_Z) == null, "la sonde a fait charger le chunk");
        helper.assertTrue(lu == 0.0, "un fluide lu sans chunk : " + lu);
        helper.succeed();
    }

    /**
     * T-1768 (R-2289) : une grande assembly dont la boîte couvre un chunk encore en route tourne sans l'attendre. Minecraft ne fait
     * tourner une entité que si les chunks voisins, à deux de distance, sont prêts ; mais à chaque tick il lit le fluide de toute sa
     * boîte, et ce qu'il vérifie avant ({@code hasChunk}) est vrai dès qu'un billet demande un chunk. Au troisième, le serveur
     * s'arrêtait jusqu'à ce qu'il soit généré.
     */
    @GameTest(template = "test/plancher", batch = "fluide_chunk_en_route", timeoutTicks = 400)
    public static void t1768_UneGrandeAssemblyNAttendPasUnChunkEnRoute(GameTestHelper helper) {
        ServerLevel monde = helper.getLevel();
        AxionEntity[] engin = new AxionEntity[1];
        int[] depart = new int[1];
        monde.getChunkSource().addRegionTicket(BILLET, LA, 2, LA);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(monde.isPositionEntityTicking(LA.getWorldPosition())
                        && monde.getChunkSource().getChunkNow(LA.x + 2, LA.z) != null, "son chunk tourne"))
                .thenExecute(() -> {
                    engin[0] = AssembliesDeTest.poser(monde, "axion:test/vehicule",
                            new Vec3(LA.getMiddleBlockX(), 300.0, LA.getMiddleBlockZ()), new float[] {0f, 0f, 0f, 1f});
                    allonge = new Allonge(engin[0]);
                    MinecraftForge.EVENT_BUS.register(allonge);
                    TrajectoireGameTests.FilsOccupes.prendre();
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(TrajectoireGameTests.FilsOccupes.tenus() && engin[0].tickCount > 1, "elle tourne, fils tenus");
                    helper.assertTrue(!monde.hasChunk(EN_ROUTE.x, EN_ROUTE.z), "personne n'a demandé le chunk");
                })
                .thenExecute(() -> {
                    monde.getChunkSource().addRegionTicket(BILLET, EN_ROUTE, 0, EN_ROUTE);
                    depart[0] = engin[0].tickCount;
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(allonge.couvre, "sa boîte le couvre pendant son tick");
                    helper.assertTrue(monde.hasChunk(EN_ROUTE.x, EN_ROUTE.z), "le chunk est demandé");
                    helper.assertTrue(engin[0].tickCount - depart[0] >= 20, "elle tourne : " + (engin[0].tickCount - depart[0]));
                    helper.assertTrue(monde.getChunkSource().getChunkNow(EN_ROUTE.x, EN_ROUTE.z) == null,
                            "le serveur a attendu le chunk");
                })
                .thenExecute(() -> engin[0].discard())
                .thenSucceed();
    }

    /**
     * Donne à un engin une emprise de 45 m devant lui, jusque dans le troisième chunk, juste avant que son monde ne tourne : à la fin
     * de chaque tick, le natif remet la vraie. Rien ne dépasse derrière : un chunk que personne n'a demandé y suffirait pour que
     * Minecraft ne lise aucun fluide, et l'essai ne prouverait rien.
     */
    public static final class Allonge {

        private final AxionEntity engin;
        /** Vrai si la boîte que ce tick a lue couvrait le chunk en route. */
        private boolean couvre;

        private Allonge(AxionEntity engin) {
            this.engin = engin;
        }

        @SubscribeEvent
        public void avantLeMonde(TickEvent.LevelTickEvent event) {
            if (event.phase == TickEvent.Phase.START && event.level == engin.level()) {
                engin.setBodyBounds(new float[] {-2f, 0f, -2f}, new float[] {45f, 3f, 2f});
                couvre = engin.getBoundingBox().maxX > EN_ROUTE.getMinBlockX()
                        && engin.getBoundingBox().minX > LA.getMinBlockX();
            }
        }
    }

    /** Rouge ou vert, l'essai ne laisse ni fils tenus ni chunks chargés. */
    @AfterBatch(batch = "fluide_chunk_en_route")
    public static void apresLeChunkEnRoute(ServerLevel monde) {
        TrajectoireGameTests.FilsOccupes.rendre();
        if (allonge != null) {
            MinecraftForge.EVENT_BUS.unregister(allonge);
            allonge = null;
        }
        monde.getChunkSource().removeRegionTicket(BILLET, LA, 2, LA);
        monde.getChunkSource().removeRegionTicket(BILLET, EN_ROUTE, 0, EN_ROUTE);
    }
}
