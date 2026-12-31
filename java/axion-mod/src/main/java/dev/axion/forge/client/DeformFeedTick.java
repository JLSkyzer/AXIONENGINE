package dev.axion.forge.client;

import dev.axion.bootstrap.BootstrapOutcome;
import dev.axion.bridge.BufferKinds;
import dev.axion.bridge.NativeBridge;
import dev.axion.diag.JavaMetrics;
import dev.axion.forge.AssemblyRuntime;
import dev.axion.forge.AxionEntity;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.physics.FollowReader;
import dev.axion.render.DeformFeed;
import java.nio.ByteBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Une fois par tick du client, le champ de déformation passe du natif au rendu (ADR-246, C-68) : {@link DeformFeed} lit
 * {@code DEFORM_OUT} après le rejeu, et {@link DeformClient#feed} le range pour l'image qui suit.
 *
 * <p>Ce chemin sert une partie dont le natif tient le champ lui-même : l'assembly du serveur intégré. Chez un client distant,
 * {@link ClientDeformation} rejoue ce que le serveur envoie (ADR-240), et ce pont se tait : un tick, un rejeu.
 */
final class DeformFeedTick {

    private static final Logger LOGGER = LoggerFactory.getLogger(DeformFeedTick.class);

    private static final JavaMetrics.Metric FED = JavaMetrics.GLOBAL.counter("axion.render.deform_pages_fed", "count");
    private static final JavaMetrics.Metric LOST = JavaMetrics.GLOBAL.counter("axion.render.deform_feeds_lost", "count");

    private static DeformFeed feed;
    private static FollowReader follow;
    private static long feedContext;
    /** Une perte est déjà au journal : les suivantes se comptent seulement. */
    private static boolean warned;

    private DeformFeedTick() {}

    /**
     * Un tick du client.
     *
     * @param runtime le runtime, ou {@code null}
     * @param minecraft le client
     */
    static void tick(AxionRuntime runtime, Minecraft minecraft) {
        BootstrapOutcome outcome = runtime == null ? null : runtime.outcome();
        if (outcome == null || !outcome.isReady() || minecraft.level == null || minecraft.isPaused()
                || ClientDeformation.active()) {
            return;
        }
        long context = outcome.context();
        if (feed == null || feedContext != context) {
            feed = new DeformFeed(new Crossing(context), DeformClient::feed, BufferKinds.DEFORM_OUT_SCHEMA);
            follow = new FollowReader(context);
            feedContext = context;
            warned = false;
        }
        pump(feed);
        // CAP-124 : en solo, l'entité du client n'est pas celle du serveur ; elle lit le même champ.
        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (entity instanceof AxionEntity assembly) {
                assembly.pollFollow(assembly.getId(), AssemblyRuntime.GENERATION, follow);
            }
        }
    }

    /**
     * Un passage du natif au rendu, compté : ce qui se perd se dit au journal, une fois. Le champ d'un serveur distant y passe
     * aussi ({@link ClientDeformation}).
     *
     * @param bridge le pont
     */
    static void pump(DeformFeed bridge) {
        long before = bridge.refused() + bridge.failed();
        FED.add(bridge.pump());
        long lost = bridge.refused() + bridge.failed() - before;
        if (lost > 0) {
            LOST.add(lost);
            if (!warned) {
                warned = true;
                LOGGER.warn("AXION : le champ de déformation ne passe pas du natif au rendu : {} dépôt(s) refusé(s), {} appel(s)"
                        + " en échec, dernier code {}", bridge.refused(), bridge.failed(), bridge.lastCode());
            }
        }
    }

    /** {@return où en est le pont, pour un diagnostic} */
    static String state() {
        return feed == null ? "aucun pont" : "pages confiées " + feed.fed() + ", refusées " + feed.refused() + ", échecs "
                + feed.failed() + ", dernier code " + feed.lastCode();
    }

    /** Oublie le pont : le monde se ferme, ou le contexte change. */
    static void reset() {
        feed = null;
        warned = false;
    }

    /** Le natif, par la frontière. */
    private record Crossing(long context) implements DeformFeed.Native {

        @Override
        public int replay(long[] pages) {
            return NativeBridge.replayDeformation(context, 0, pages);
        }

        @Override
        public ByteBuffer acquire() {
            return NativeBridge.acquire(context, BufferKinds.DEFORM_OUT, 0);
        }

        @Override
        public void release(int generation) {
            NativeBridge.release(context, BufferKinds.DEFORM_OUT, generation);
        }
    }
}
