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
 * ADR-212, tranche 1 : le chargement de la trajectoire d'un véhicule piloté (CAP-35), dans l'End, loin de tout ce
 * qui est généré, où aucun joueur ni chunk d'apparition ne charge rien.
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

    private TrajectoireGameTests() {}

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
    @GameTest(template = "test/plancher", timeoutTicks = 600)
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
                    helper.assertTrue(vehicule[0].getX() >= DEPART_X + DISTANCE,
                            "en vol : " + vehicule[0].position() + ", " + vitesse);
                })
                .thenExecute(() -> {
                    helper.assertTrue(!absent[0], "un chunk absent sous le véhicule pendant le vol");
                    helper.assertTrue(vehicule[0].currentVelocity(false).x > 0.8 * VITESSE,
                            "aucun mur n'a arrêté le vol : " + vehicule[0].currentVelocity(false));
                    List<Column> tenues = TrajectoryRuntime.current().held();
                    helper.assertTrue(!tenues.isEmpty(), "des colonnes tenues");
                    bout[0] = tenues.get(tenues.size() - 1);
                    helper.assertTrue(bout[0].x() > (vehicule[0].getX() + 64) / 16,
                            "le bout du couloir est devant : " + bout[0] + " pour " + vehicule[0].position());
                    helper.assertTrue(tenues.stream().noneMatch(c -> c.x() < vehicule[0].chunkPosition().x - 2),
                            "rien derrière : " + tenues);
                    pilote.stopRiding();
                })
                .thenWaitUntil(() -> helper.assertTrue(TrajectoryRuntime.current().held().isEmpty(),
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
}
