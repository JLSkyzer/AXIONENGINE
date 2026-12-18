package dev.axion.forge;

import static dev.axion.forge.SurfacesMobilesGameTests.DESSUS_BANDE;
import static dev.axion.forge.SurfacesMobilesGameTests.DESSUS_DALLE;
import static dev.axion.forge.SurfacesMobilesGameTests.IDENTITE;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-216 D7, axe Coût (R-639, CAP-78) : ce que le portage par une surface mobile coûte par entité, mesuré sur le thread du
 * serveur. L'essai ne borne rien, il mesure ; le journal le dit ({@code axion.mesure}).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class SurfacesMobilesMesureGameTests {

    private SurfacesMobilesMesureGameTests() {}

    /** Les mesures du coût : appels chauds, puis mesurés. */
    private static final int CHAUFFE = 200;
    private static final int MESURES = 2000;

    /**
     * ADR-216 D7, coût : ce que le portage ajoute par entité sur une surface, mesuré sur le thread du serveur — la surface
     * sous elle et sa vitesse ({@code surfaceDrive}), le pas arrêté par les blocs et les assemblies
     * ({@code AssemblyCollision.drive}, un dixième de bloc, aller puis retour), contre le {@code setPos} du portage par le
     * corps, et la lecture sur une assembly sans surface. Le journal dit p50 et p99 en microsecondes ; l'essai ne borne
     * rien, il mesure.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300, batch = "adr216_surfaces_mesure")
    public static void adr216_leCoutDuPortageSurUneSurfaceSeMesure(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity tapis = AssembliesDeTest.poser(helper, "axion:test/tapis", new Vec3(8.5, DESSUS_DALLE, 8.5), IDENTITE);
        AxionEntity siege = AssembliesDeTest.poser(helper, "axion:test/siege", new Vec3(8.5, DESSUS_DALLE, 2.0), IDENTITE);
        Pig cochon = EntityType.PIG.create(helper.getLevel());
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(tapis.hasPhysicalBounds() && siege.hasPhysicalBounds()
                        && tapis.collisionPoses() != null && siege.collisionPoses() != null, "les assemblies sont simulées"))
                .thenExecute(() -> SurfacesMobilesGameTests.poserCochon(helper, cochon, new Vec3(8.0, DESSUS_BANDE + 1.0, 11.0)))
                .thenWaitUntil(() -> helper.assertTrue(CarrySupports.of(cochon) != null
                        && CarrySupports.of(cochon).collider() >= 0, "le cochon repose sur le tapis"))
                .thenExecute(() -> {
                    CarrySupports.Support support = CarrySupports.of(cochon);
                    double[] poses = tapis.collisionPoses();
                    double[] normale = support.normal();
                    int corps = support.body();
                    int collider = support.collider();
                    helper.assertTrue(tapis.surfaceDrive(poses, corps, collider, normale).driven(),
                            "la bande l'entraîne : " + tapis.surfaceDrive(poses, corps, collider, normale).reason());
                    long[] lecture = mesurer(() -> tapis.surfaceDrive(poses, corps, collider, normale));
                    double[] posesSiege = siege.collisionPoses();
                    long[] sansSurface = mesurer(() -> siege.surfaceDrive(posesSiege, 0, 0, new double[] {0.0, 1.0, 0.0}));
                    double[] sens = {0.1};
                    long[] pas = mesurer(() -> {
                        AssemblyCollision.drive(cochon, new double[] {0.0, 0.0, sens[0]});
                        sens[0] = -sens[0];
                    });
                    long[] place = mesurer(() -> {
                        cochon.setPos(cochon.getX(), cochon.getY(), cochon.getZ() + sens[0]);
                        sens[0] = -sens[0];
                    });
                    org.slf4j.LoggerFactory.getLogger("axion.mesure").info(
                            "AXION mesure ADR-216 D7 : par entité portée et par tick — la surface sous elle et sa vitesse"
                            + " p50 {} µs, p99 {} µs ; la même lecture sur une assembly sans surface p50 {} µs, p99 {} µs ;"
                            + " le pas de la surface, arrêté par les blocs et les assemblies, p50 {} µs, p99 {} µs ; le"
                            + " setPos du portage par le corps, pour comparer, p50 {} µs, p99 {} µs ({} appels chacun)",
                            micros(lecture[0]), micros(lecture[1]), micros(sansSurface[0]), micros(sansSurface[1]),
                            micros(pas[0]), micros(pas[1]), micros(place[0]), micros(place[1]), MESURES);
                    helper.assertTrue(lecture[0] > 0 && pas[0] > 0, "des mesures");
                    cochon.discard();
                })
                .thenSucceed();
    }

    /** {@return p50 et p99 d'un appel, en nanosecondes, après {@link #CHAUFFE} appels chauds} */
    private static long[] mesurer(Runnable appel) {
        for (int i = 0; i < CHAUFFE; i++) {
            appel.run();
        }
        long[] durees = new long[MESURES];
        for (int i = 0; i < MESURES; i++) {
            long debut = System.nanoTime();
            appel.run();
            durees[i] = System.nanoTime() - debut;
        }
        java.util.Arrays.sort(durees);
        return new long[] {durees[MESURES / 2], durees[MESURES * 99 / 100]};
    }

    private static String micros(long nanos) {
        return String.format(java.util.Locale.ROOT, "%.2f", nanos / 1000.0);
    }
}
