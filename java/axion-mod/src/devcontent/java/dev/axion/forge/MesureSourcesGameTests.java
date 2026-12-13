package dev.axion.forge;

import dev.axion.api.AxionApi;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le coût de la trame des sources qu'un contrôleur lit (ADR-204, tranche 4), écrit au journal ({@code MESURE SOURCES}) :
 * huit luges puis huit bras tenus, leur contrôleur relevant le temps de construire la trame à chaque tick. Seul dans son
 * lot, pour ne pas mesurer les essais voisins. Il vérifie que les contrôleurs ont lu ; il ne juge aucune durée.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class MesureSourcesGameTests {

    private static final Logger LOGGER = LoggerFactory.getLogger(MesureSourcesGameTests.class);
    private static final double DESSUS_DALLE = 2.0;
    private static final int ASSEMBLIES = 8;
    /** Les relevés écartés, le temps que la machine virtuelle compile le chemin, puis ceux qui comptent. */
    private static final int CHAUFFE = 800;
    private static final int RELEVES = 1600;

    private MesureSourcesGameTests() {}

    @GameTest(template = "test/plancher_16", batch = "mesure_sources", timeoutTicks = 800)
    public static void adr204_leCoutDeLaTrameDesSourcesSeMesure(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        ControleursDeTest.TRAMES.clear();
        List<AxionEntity> posees = new ArrayList<>();
        for (int i = 0; i < ASSEMBLIES; i++) {
            posees.add(AssembliesDeTest.poser(helper, "axion:example/jet_sled",
                    new Vec3(1.5 + 1.8 * i, DESSUS_DALLE + 0.05, 4.0), new float[] {0f, 0f, 0f, 1f}));
            posees.add(AssembliesDeTest.poser(helper, "axion:test/bras_tenu",
                    new Vec3(1.5 + 1.8 * i, DESSUS_DALLE + 0.05, 11.0), new float[] {0f, 0f, 0f, 1f}));
        }
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(posees.stream().allMatch(AxionEntity::hasPhysicalBounds),
                        "simulées"))
                .thenExecute(() -> {
                    for (int i = 0; i < posees.size(); i++) {
                        AxionApi.get().assemblies().byEntity(posees.get(i)).orElseThrow().vehicle().orElseThrow()
                                .attach(i % 2 == 0 ? "axion:test/chronometre_luge" : "axion:test/chronometre_bras");
                    }
                })
                .thenWaitUntil(() -> {
                    for (String cle : new String[] {"luge", "bras"}) {
                        List<Long> releves = ControleursDeTest.TRAMES.getOrDefault(cle, List.of());
                        helper.assertTrue(releves.size() >= CHAUFFE + RELEVES,
                                cle + " : " + releves.size() + " relevé(s)");
                    }
                })
                .thenExecute(() -> {
                    for (String cle : new String[] {"luge", "bras"}) {
                        List<Long> releves = ControleursDeTest.TRAMES.get(cle);
                        long[] tries = releves.subList(CHAUFFE, releves.size()).stream().mapToLong(Long::longValue)
                                .sorted().toArray();
                        int n = tries.length;
                        helper.assertTrue(tries[0] > 0, "la trame a été construite pour chaque lecture");
                        LOGGER.info("MESURE SOURCES {} : {} relevés, p50 {} µs, p90 {} µs, p99 {} µs, max {} µs", cle,
                                n, tries[n / 2] / 1000.0, tries[n * 9 / 10] / 1000.0, tries[n * 99 / 100] / 1000.0,
                                tries[n - 1] / 1000.0);
                    }
                    posees.forEach(AxionEntity::discard);
                })
                .thenSucceed();
    }
}
