package dev.axion.forge.client;

import dev.axion.bootstrap.BootstrapOutcome;
import dev.axion.bridge.BufferKinds;
import dev.axion.bridge.NativeBridge;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.render.DeformFeed;
import java.nio.ByteBuffer;
import net.minecraft.client.Minecraft;

/**
 * Une fois par tick du client, le champ de déformation passe du natif au rendu (ADR-246, C-68) : {@link DeformFeed} lit
 * {@code DEFORM_OUT} après le rejeu, et {@link DeformClient#feed} le range pour l'image qui suit.
 *
 * <p>Ce chemin sert une partie dont le natif tient le champ lui-même : l'assembly du serveur intégré. Chez un client distant,
 * {@link ClientDeformation} rejoue ce que le serveur envoie (ADR-240), et ce pont se tait : un tick, un rejeu.
 */
final class DeformFeedTick {

    private static DeformFeed feed;
    private static long feedContext;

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
            feedContext = context;
        }
        feed.pump();
    }

    /** Oublie le pont : le monde se ferme, ou le contexte change. */
    static void reset() {
        feed = null;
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
