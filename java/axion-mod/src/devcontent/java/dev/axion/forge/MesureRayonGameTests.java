package dev.axion.forge;

import dev.axion.api.AxionApi;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le coût d'un rayon d'un mod contre les assemblies, écrit au journal ({@code MESURE RAYON}) : la mesure sur laquelle
 * repose le défaut de {@code budgets.query_ns_per_tick} (ADR-193 D3). Il vérifie ce que chaque rayon mesuré touche ; il
 * ne juge aucune durée.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class MesureRayonGameTests {

    private static final Logger LOGGER = LoggerFactory.getLogger(MesureRayonGameTests.class);
    private static final double DESSUS_DALLE = 2.0;
    private static final int APPELS = 4000;

    private MesureRayonGameTests() {}

    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void adr193_LeCoutDUnRayonSeMesure(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity remorque = AssembliesDeTest.poser(helper, "axion:test/remorque",
                new Vec3(8.0, DESSUS_DALLE + 0.3, 12.0), new float[] {0f, 0f, 0f, 1f});
        List<AxionEntity> maillons = new ArrayList<>();
        for (int x = 0; x < 8; x++) {
            for (int z = 0; z < 5; z++) {
                maillons.add(AssembliesDeTest.poser(helper, "axion:test/maillon",
                        new Vec3(1.0 + x * 1.8, DESSUS_DALLE + 0.05, 1.0 + z * 1.6), new float[] {0f, 0f, 0f, 1f}));
            }
        }
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(remorque.hasPhysicalBounds()
                        && maillons.stream().allMatch(AxionEntity::hasPhysicalBounds), "simulées"))
                .thenIdle(60)
                .thenExecute(() -> {
                    var level = helper.getLevel();
                    var rayons = AxionApi.get().physics();
                    var budget = AssemblyRays.budgetOf(false);
                    long tick = AssemblyRays.budgetTick(level);
                    AABB boite = remorque.getBoundingBox();
                    Vec3 depart = new Vec3(boite.getCenter().x, boite.maxY + 3.0, boite.getCenter().z);
                    Vec3 chute = new Vec3(0.0, -8.0, 0.0);
                    Vec3 loin = depart.add(0.0, 60.0, 0.0);
                    // À mi-hauteur d'une rangée de maillons, sur toute sa longueur.
                    AABB premier = maillons.get(0).getBoundingBox();
                    Vec3 rangee = new Vec3(premier.minX - 1.0, premier.getCenter().y, premier.getCenter().z);
                    Vec3 bout = rangee.add(15.0, 0.0, 0.0);
                    try {
                        // La première passe chauffe, la seconde se lit.
                        for (String passe : new String[] {"chauffe", "mesure"}) {
                            // Chercher quel mod lance un rayon, compté à part de son temps : ici aucun, le cas le plus
                            // long, la pile parcourue jusqu'à sa borne.
                            mesurer(passe + " : chercher le mod appelant, sans mod dans la pile", () ->
                                    helper.assertTrue(CallingMod.id().isEmpty(), "aucun mod"));
                            mesurer(passe + " : exact, à la verticale d'une remorque", () -> {
                                budget.forget();
                                helper.assertTrue(rayons.raycast(level, depart, depart.add(chute)).isPresent(),
                                        "la remorque");
                            });
                            mesurer(passe + " : exact, le long d'une rangée de 8 maillons parmi 41 assemblies", () -> {
                                budget.forget();
                                helper.assertTrue(rayons.raycast(level, rangee, bout).isPresent(), "la rangée");
                            });
                            mesurer(passe + " : exact, à côté de tout", () -> {
                                budget.forget();
                                helper.assertTrue(rayons.raycast(level, loin, loin.add(chute)).isEmpty(), "rien");
                            });
                            mesurer(passe + " : sur la definition posée (chemin du client), la remorque", () ->
                                    helper.assertTrue(AssemblyRays.posed(remorque, depart, chute) != null, "posée"));
                            mesurer(passe + " : approché, le long de la même rangée", () -> {
                                budget.spend(tick, Long.MAX_VALUE, 1);
                                helper.assertTrue(rayons.raycast(level, rangee, bout)
                                        .map(hit -> hit.approximate()).orElse(false), "la rangée, approchée");
                            });
                        }
                    } finally {
                        // Les autres essais du même tick gardent leurs rayons exacts.
                        budget.forget();
                    }
                })
                .thenSucceed();
    }

    private static void mesurer(String nom, Runnable rayon) {
        long[] temps = new long[APPELS];
        for (int i = 0; i < APPELS; i++) {
            long debut = System.nanoTime();
            rayon.run();
            temps[i] = System.nanoTime() - debut;
        }
        Arrays.sort(temps);
        LOGGER.info("MESURE RAYON {} — {} appels : médiane {} ns, p95 {} ns, p99 {} ns, le plus long {} ns", nom,
                APPELS, temps[APPELS / 2], temps[APPELS * 95 / 100], temps[APPELS * 99 / 100], temps[APPELS - 1]);
    }
}
