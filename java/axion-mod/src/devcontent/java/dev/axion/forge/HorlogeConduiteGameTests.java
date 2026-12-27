package dev.axion.forge;

import dev.axion.forge.net.JoueurSimule;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/** R-2412 : l'échéance des tâches de chunks, dans le vrai serveur, avec et sans joueur au volant. */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class HorlogeConduiteGameTests {

    /** Seul dans son lot : un conducteur d'un autre essai ramènerait l'échéance. */
    private static final String LOT = "adr212_horloge_conduite";
    private static final int TICKS = 40;
    /** Une échéance que Minecraft ne fixe jamais. */
    private static final long LOINTAINE = Long.MAX_VALUE;

    private HorlogeConduiteGameTests() {}

    /**
     * T-1273 : sans conducteur, rien ne touche à l'échéance des tâches de chunks après un tick ; dès qu'un joueur
     * tient un volant, elle est ramenée, avant la première tâche de chunk. Rouge sans {@link DrivenClock}.
     */
    @GameTest(template = "test/plancher", batch = LOT, timeoutTicks = 400)
    public static void t1273_UnConducteurRameneLEcheanceDesChunks(GameTestHelper helper) {
        MinecraftServer serveur = helper.getLevel().getServer();
        Vec3 depart = new Vec3(4.0, 2.05, 4.0);
        AtomicInteger vus = new AtomicInteger();
        AtomicInteger ramenees = new AtomicInteger();
        JoueurSimule pilote = JoueurSimule.rejoindre(helper.getLevel(), "axion-horloge", helper.absoluteVec(depart));
        AxionEntity vehicule = AssembliesDeTest.poser(helper, "axion:test/vehicule", depart, new float[] {0f, 0f, 0f, 1f});
        helper.startSequence()
                .thenWaitUntil(() -> {
                    pilote.tick();
                    helper.assertTrue(vehicule.simulated(), "le véhicule est simulé");
                })
                .thenExecuteFor(TICKS, () -> {
                    pilote.tick();
                    relever(serveur, vus, ramenees);
                })
                .thenExecute(() -> {
                    helper.assertTrue(vus.get() >= TICKS / 2, "échéances vues : " + vus.get());
                    helper.assertTrue(ramenees.get() == 0, "sans conducteur, ramenées : " + ramenees.get());
                    helper.assertTrue(vehicule.sit(pilote.joueur(), 0), "assis au volant");
                    vus.set(0);
                })
                .thenIdle(2)
                .thenExecuteFor(TICKS, () -> {
                    pilote.tick();
                    relever(serveur, vus, ramenees);
                })
                .thenExecute(() -> {
                    helper.assertTrue(vus.get() >= TICKS / 2, "échéances vues : " + vus.get());
                    helper.assertTrue(ramenees.get() == vus.get(),
                            "un joueur conduit, ramenées : " + ramenees.get() + " sur " + vus.get());
                    vehicule.discard();
                    pilote.quitter();
                })
                .thenSucceed();
    }

    /**
     * Pose une échéance lointaine avant les tâches de la fin du tick, puis la relit après elles : les tâches du serveur se vident
     * dans l'ordre, avant celles des chunks. L'échéance de Minecraft ne se compare pas ici : le serveur de GameTests ne dort
     * jamais, et l'heure de son tick suivant est loin devant. Elle est rendue telle quelle si rien ne l'a ramenée.
     */
    private static void relever(MinecraftServer serveur, AtomicInteger vus, AtomicInteger ramenees) {
        serveur.tell(new TickTask(serveur.getTickCount(), () -> {
            long minecraft = serveur.delayedTasksMaxNextTickTime;
            serveur.delayedTasksMaxNextTickTime = LOINTAINE;
            serveur.tell(new TickTask(serveur.getTickCount(), () -> {
                vus.incrementAndGet();
                if (serveur.delayedTasksMaxNextTickTime == LOINTAINE) {
                    serveur.delayedTasksMaxNextTickTime = minecraft;
                } else {
                    ramenees.incrementAndGet();
                }
            }));
        }));
    }
}
