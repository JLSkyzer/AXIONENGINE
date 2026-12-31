package dev.axion.forge;

import com.mojang.logging.LogUtils;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Quaternionf;
import org.slf4j.Logger;

/**
 * R-644 : un engin garé à cheval sur plusieurs chunks revient là où il était quand son monde se rouvre, même si ses chunks
 * n'arrivent pas ensemble. Une section dont le chunk manque est pleine (R-640) : un corps né dedans en serait expulsé.
 * Contenu de développement, jamais empaqueté (R-1790).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class ReouvertureGameTests {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final float[] DROIT = {0f, 0f, 0f, 1f};
    private static final String VOITURE = "axion:test/vehicule_tole";

    /** Un ticket qui ne rend complet que son chunk : ses voisins ne sont demandés par personne. */
    private static final TicketType<ChunkPos> SEUL =
            TicketType.create("axion_essai_reouverture", Comparator.comparingLong(ChunkPos::toLong), 40);

    private ReouvertureGameTests() {}

    /**
     * T-1753 : garé au coin de quatre chunks, son chunk revient seul et les trois autres deux secondes après.
     */
    @GameTest(template = "test/plancher", batch = "reouverture_coin", timeoutTicks = 2400)
    public static void t1753_SesVoisinsArriventApresLui(GameTestHelper helper) {
        rouvrir(helper, new ChunkPos(7600, 3800), 0.0, true);
    }

    /**
     * T-1754 : garé à moins de deux mètres du bord, seul son capot dépasse chez les voisins ; tous sont demandés ensemble.
     */
    @GameTest(template = "test/plancher", batch = "reouverture_bord", timeoutTicks = 2400)
    public static void t1754_SeulSonCapotDepasse(GameTestHelper helper) {
        rouvrir(helper, new ChunkPos(7700, 3800), 1.7, false);
    }

    /**
     * Pose, laisse reposer, décharge, recharge, et compare.
     *
     * @param sien le chunk de l'engin ; son coin de moindres coordonnées est le coin commun aux quatre
     * @param retrait distance de l'engin à ce coin, sur x et sur z
     * @param seul vrai si son chunk revient d'abord seul
     */
    private static void rouvrir(GameTestHelper helper, ChunkPos sien, double retrait, boolean seul) {
        ServerLevel monde = helper.getLevel().getServer().getLevel(Level.OVERWORLD);
        List<ChunkPos> quatre = List.of(sien, new ChunkPos(sien.x - 1, sien.z), new ChunkPos(sien.x, sien.z - 1),
                new ChunkPos(sien.x - 1, sien.z - 1));
        AxionEntity[] engin = new AxionEntity[1];
        Vec3[] garee = new Vec3[1];
        Quaternionf[] cap = new Quaternionf[1];
        long[] horloge = {0L};
        long[] seulJusque = {-1L};
        double[] pire = {0.0};
        quatre.forEach(c -> monde.setChunkForced(c.x, c.z, true));
        helper.onEachTick(() -> {
            horloge[0]++;
            if (horloge[0] < seulJusque[0]) {
                monde.getChunkSource().addRegionTicket(SEUL, sien, 0, sien);
            }
            if (garee[0] != null && monde.getEntity(engin[0].getUUID()) instanceof AxionEntity relu && relu != engin[0]) {
                engin[0] = relu;
                LOGGER.info("[réouverture] tick {} : relu en {}, voisins {}", horloge[0], relu.position(), etats(monde, quatre));
            }
            if (garee[0] != null && !engin[0].isRemoved()) {
                double ecart = engin[0].position().distanceTo(garee[0]);
                if (ecart > pire[0] + 0.01) {
                    pire[0] = ecart;
                    LOGGER.info("[réouverture] tick {} : à {} m de sa place, {}, simulé {}, voisins {}", horloge[0],
                            String.format(Locale.ROOT, "%.3f", ecart), engin[0].position(), engin[0].simulated(),
                            etats(monde, quatre));
                }
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(quatre.stream()
                        .allMatch(c -> monde.isPositionEntityTicking(c.getWorldPosition())), "les quatre chunks sont là"))
                .thenExecute(() -> {
                    double x = sien.getMinBlockX() + retrait;
                    double z = sien.getMinBlockZ() + retrait;
                    int sol = monde.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) x, (int) z);
                    Vec3 pose = new Vec3(x, sol + 0.05, z);
                    ObservateursDeTest.declarer(monde, pose);
                    engin[0] = AssembliesDeTest.poser(monde, VOITURE, pose, DROIT);
                })
                .thenIdle(100)
                .thenExecute(() -> {
                    garee[0] = engin[0].position();
                    cap[0] = engin[0].orientation();
                    LOGGER.info("[réouverture] garée en {}, emprise {}", garee[0], engin[0].getBoundingBox());
                    quatre.forEach(c -> monde.setChunkForced(c.x, c.z, false));
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        engin[0].getRemovalReason() == Entity.RemovalReason.UNLOADED_TO_CHUNK
                                && quatre.stream().allMatch(c -> monde.getChunkSource().getChunkNow(c.x, c.z) == null),
                        "les quatre chunks se déchargent"))
                .thenExecute(() -> {
                    if (seul) {
                        seulJusque[0] = horloge[0] + 60;
                    } else {
                        quatre.forEach(c -> monde.setChunkForced(c.x, c.z, true));
                    }
                })
                .thenIdle(seul ? 40 : 1)
                .thenExecute(() -> quatre.forEach(c -> monde.setChunkForced(c.x, c.z, true)))
                .thenWaitUntil(() -> helper.assertTrue(!engin[0].isRemoved() && engin[0].simulated(), "l'engin est revenu"))
                .thenIdle(100)
                .thenExecute(() -> {
                    Vec3 place = engin[0].position();
                    float tourne = Math.abs(engin[0].orientation().difference(cap[0], new Quaternionf()).normalize().angle());
                    engin[0].discard();
                    quatre.forEach(c -> monde.setChunkForced(c.x, c.z, false));
                    helper.assertTrue(pire[0] < 0.05 && place.distanceTo(garee[0]) < 0.05, String.format(Locale.ROOT,
                            "garée en %s, elle revient en %s ; %.3f m au pire, tournée de %.3f rad", garee[0], place, pire[0],
                            tourne));
                })
                .thenSucceed();
    }

    private static String etats(ServerLevel monde, List<ChunkPos> chunks) {
        StringBuilder dit = new StringBuilder();
        for (ChunkPos c : chunks) {
            dit.append(monde.getChunkSource().getChunkNow(c.x, c.z) != null ? "là " : monde.hasChunk(c.x, c.z) ? "en route "
                    : "absent ");
        }
        return dit.toString().trim();
    }
}
