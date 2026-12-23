package dev.axion.forge;

import dev.axion.AxionMod;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Le rythme du serveur pour un lot de GameTests qui juge une avance sur le temps réel (ADR-212, T-465).
 *
 * <p>Le serveur de GameTests ne dort pas entre deux ticks : son {@code waitUntilNextTick} est remplacé par un simple
 * passage des tâches en attente, et la simulation tourne à plus de 100 ticks par seconde. Tout ce qui se règle en
 * ticks — la durée d'un ticket (40 ticks), le vol d'un véhicule — passe alors dix fois plus vite que ce qui se règle en
 * temps réel : la génération d'un chunk, le chargement de ses entités (écriture et lecture disque, fils de travail du
 * serveur). T-465 lance un véhicule à pleine vitesse sur un terrain que seul le chargement de sa trajectoire prépare, à
 * 64 blocs d'un terrain prêt : sur un serveur à 20 ticks par seconde, comme en jeu, le chunk a 2 s pour être là ; au
 * rythme des GameTests, 0,2 s, et l'essai ne jugeait plus la trajectoire mais la vitesse de la machine (CI GitHub du
 * 2026-12-18, deux passages rouges de suite, sans changement du moteur).
 *
 * <p>Ce rythme rend le vol fidèle au jeu ; il ne suffit pas à T-465, qui échoue encore par moments à la CI pour une cause
 * non trouvée (ADR-212, suite de la précision du 2026-12-18).
 *
 * <p>Pendant un lot qui la demande, ce gestionnaire attend la fin des 50 ms de chaque tick, comme le fait un vrai
 * serveur, en exécutant les tâches en attente pendant l'attente ({@code managedBlock}) : la génération et le chargement
 * des chunks avancent comme en jeu. Hors de ces lots, rien ne change.
 *
 * <p>Contenu de développement, jamais empaqueté (R-1790). Sur le thread du serveur seulement.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class RythmeDeTest {

    /** La durée d'un tick d'un serveur à 20 ticks par seconde, en nanosecondes. */
    private static final long TICK_NANOS = 50_000_000L;

    private static volatile boolean impose;
    private static long debutDuTick;

    private RythmeDeTest() {}

    /** Impose le rythme de 20 ticks par seconde aux ticks qui suivent ; à rendre par {@link #rendre()}. */
    static void imposer() {
        impose = true;
        debutDuTick = System.nanoTime();
    }

    /** Rend au serveur son rythme de GameTests. */
    static void rendre() {
        impose = false;
    }

    /**
     * Attend la fin des 50 ms du tick qui se termine, quand le lot en en demande le rythme.
     *
     * @param event fin d'un tick du serveur
     */
    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !impose || !(event.getServer() instanceof GameTestServer serveur)) {
            return;
        }
        long fin = debutDuTick + TICK_NANOS;
        serveur.managedBlock(() -> System.nanoTime() >= fin);
        // Un tick en retard ne se rattrape pas : le suivant repart de maintenant.
        debutDuTick = Math.max(fin, System.nanoTime() - TICK_NANOS / 2);
    }
}
