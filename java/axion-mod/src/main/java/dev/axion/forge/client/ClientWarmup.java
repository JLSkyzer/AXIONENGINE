package dev.axion.forge.client;

import com.mojang.logging.LogUtils;
import dev.axion.AxionMod;
import dev.axion.forge.EntityPresenceBridge;
import dev.axion.forge.ForgeWorldCollisionSource;
import dev.axion.net.PredictionWarmup;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

/**
 * À la première connexion à un serveur distant, un fil de fond échauffe la prédiction (ADR-195 D2), pour que la prise
 * du volant ne paie pas le chargement de ses classes. Sur une connexion en mémoire il n'y a pas de monde prédit
 * (R-450) : rien n'y part.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class ClientWarmup {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Les tours de la répétition à blanc. */
    private static final int ROUNDS = 40;

    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private ClientWarmup() {}

    /** La connexion est ouverte : l'échauffement part, une fois par lancement. */
    @SubscribeEvent
    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        if (event.getConnection().isMemoryConnection() || !STARTED.compareAndSet(false, true)) {
            return;
        }
        Thread worker = new Thread(ClientWarmup::run, "axion-prediction-warmup");
        worker.setDaemon(true);
        worker.setPriority(Thread.MIN_PRIORITY);
        worker.start();
    }

    private static void run() {
        long start = System.nanoTime();
        PredictionWarmup.Report report = PredictionWarmup.run(List.of(ClientPrediction.class, ClientTiles.class,
                ClientProxies.class, ForgeWorldCollisionSource.class, EntityPresenceBridge.class), ROUNDS);
        long millis = (System.nanoTime() - start) / 1_000_000L;
        if (report.failures().isEmpty()) {
            LOGGER.info("AXION : prédiction échauffée en arrière-plan : {} classes, {} ms", report.classes().size(), millis);
        } else {
            // La prise du volant coûtera ce qu'elle coûte sans échauffement ; rien d'autre ne change.
            LOGGER.warn("AXION : prédiction échauffée en partie ({} ms) : {}", millis,
                    String.join(" ; ", report.failures()));
        }
    }
}
