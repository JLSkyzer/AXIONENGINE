package dev.axion.forge;

import dev.axion.api.vehicle.DriverInput;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-210 (R-614, R-717) : un être vivant a, pour la physique, une masse finie tirée de son volume. Une assembly le pousse
 * et n'est déviée qu'à proportion des masses ; ce que le jeu tient pour solide, fixé ou immobile reste un mur.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class MassesDEntiteGameTests {

    private static final double DESSUS_DALLE = 2.0;

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    private MassesDEntiteGameTests() {}

    /**
     * Une voiture de 1,5 t lancée sur un cheval sans IA à peine décalé : il est poussé, elle garde son cap à quelques degrés
     * près et passe la place qu'il occupait. De masse infinie, il l'arrêtait net ou la faisait pivoter.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void unChevalSurLaRouteDUneVoitureEstPousseSansLaFairePivoter(GameTestHelper helper) {
        heurterUnCheval(helper, "axion:test/vehicule_lourd", (cap, pousse, parcours, releve) -> {
            helper.assertTrue(cap < 8.0, "la voiture garde son cap : " + releve);
            helper.assertTrue(pousse > 1.0, "le cheval est poussé : " + releve);
            helper.assertTrue(parcours > 9.0, "la voiture passe la place du cheval : " + releve);
        });
    }

    /**
     * Le même cheval devant le buggy d'essai, qui pèse autant que lui : les deux se partagent l'élan. Le buggy dévie, le cheval
     * part : la déviation suit le rapport des masses, elle ne disparaît pas.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void unChevalAussiLourdQueLeBuggyPartageSonElan(GameTestHelper helper) {
        heurterUnCheval(helper, "axion:test/vehicule", (cap, pousse, parcours, releve) -> {
            helper.assertTrue(pousse > 1.0, "le cheval est poussé : " + releve);
            helper.assertTrue(cap < 25.0, "le buggy ne fait pas demi-tour : " + releve);
        });
    }

    /** Ce qu'un choc contre le cheval doit vérifier : cap au plus dévié, cheval déplacé, véhicule avancé. */
    private interface Choc {
        void juger(double cap, double pousse, double parcours, String releve);
    }

    private static void heurterUnCheval(GameTestHelper helper, String definition, Choc choc) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, definition,
                new Vec3(8.0, DESSUS_DALLE + 0.6, 14.0), IDENTITE);
        Horse cheval = EntityType.HORSE.create(helper.getLevel());
        Vec3[] place = new Vec3[1];
        Vec3[] depart = new Vec3[1];
        double[] pire = {0.0};
        boolean[] parti = {false};
        helper.onEachTick(() -> {
            if (parti[0]) {
                vehicule.drive(new DriverInput(1.0, 0, 0, 0, 0, 1));
                pire[0] = Math.max(pire[0], Math.abs(cap(vehicule)));
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(vehicule.hasPhysicalBounds(), "le véhicule est simulé"))
                .thenIdle(20)
                .thenExecute(() -> {
                    cheval.setNoAi(true);
                    cheval.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000.0);
                    cheval.setHealth(1000.0f);
                    Vec3 pose = helper.absoluteVec(new Vec3(8.5, DESSUS_DALLE, 6.0));
                    cheval.moveTo(pose.x, pose.y, pose.z, 0f, 0f);
                    helper.getLevel().addFreshEntity(cheval);
                    place[0] = cheval.position();
                    depart[0] = vehicule.position();
                    parti[0] = true;
                })
                .thenIdle(80)
                .thenExecute(() -> {
                    double pousse = cheval.position().subtract(place[0]).horizontalDistance();
                    double parcours = depart[0].z - vehicule.position().z;
                    String releve = String.format(java.util.Locale.ROOT,
                            "%s : cap dévié de %.1f° au plus, cheval poussé de %.2f blocs, véhicule avancé de %.2f blocs",
                            definition, pire[0], pousse, parcours);
                    org.slf4j.LoggerFactory.getLogger("AXION essai").info("[masse] GameTest : {}", releve);
                    vehicule.drive(DriverInput.NONE);
                    cheval.discard();
                    vehicule.discard();
                    choc.juger(pire[0], pousse, parcours, releve);
                })
                .thenSucceed();
    }

    /**
     * La masse que la physique prête à chaque genre d'entité : 125 kg par mètre cube de boîte pour un être vivant poussable
     * ({@code physics.entity_density}), la masse réglée pour un joueur, et zéro — un mur — pour le reste.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 100)
    public static void unEtreVivantPeseSonVolumeEtLeResteResteUnMur(GameTestHelper helper) {
        Horse cheval = poser(helper, EntityType.HORSE);
        attendre(helper, cheval, masseDe(cheval, 125.0), "un cheval");
        Pig cochon = poser(helper, EntityType.PIG);
        cochon.setNoAi(true);
        attendre(helper, cochon, masseDe(cochon, 125.0), "un cochon, même sans IA");
        cochon.setNoGravity(true);
        attendre(helper, cochon, 0.0, "un cochon sans IA et sans gravité, fixé par son créateur");
        cochon.setNoAi(false);
        attendre(helper, cochon, masseDe(cochon, 125.0), "un animal qui vole de lui-même");
        attendre(helper, poser(helper, EntityType.BOAT), 0.0, "un bateau");
        attendre(helper, poser(helper, EntityType.MINECART), 0.0, "un wagonnet");
        attendre(helper, poser(helper, EntityType.SHULKER), 0.0, "ce que le jeu tient pour solide");
        attendre(helper, poser(helper, EntityType.WITHER), 0.0, "un boss, par le tag axion:immovable");
        attendre(helper, helper.makeMockPlayer(), 80.0, "un joueur");
        helper.succeed();
    }

    private static double masseDe(Entity entity, double densite) {
        var boite = entity.getBoundingBox();
        return boite.getXsize() * boite.getYsize() * boite.getZsize() * densite;
    }

    private static <T extends Entity> T poser(GameTestHelper helper, EntityType<T> type) {
        T entity = type.create(helper.getLevel());
        Vec3 pose = helper.absoluteVec(new Vec3(1.5, DESSUS_DALLE, 1.5));
        entity.moveTo(pose.x, pose.y, pose.z, 0f, 0f);
        return entity;
    }

    private static void attendre(GameTestHelper helper, Entity entity, double attendue, String quoi) {
        double masse = EntityPresenceBridge.candidateOf(entity).mass();
        helper.assertTrue(Math.abs(masse - attendue) < 0.5,
                quoi + " : " + masse + " kg au lieu de " + attendue + (entity instanceof LivingEntity ? "" : " (inerte)"));
    }

    private static double cap(AxionEntity vehicule) {
        org.joml.Vector3f avant = new org.joml.Vector3f(0, 0, -1).rotate(vehicule.orientation());
        return Math.toDegrees(Math.atan2(avant.x, -avant.z));
    }
}
