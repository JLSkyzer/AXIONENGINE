package com.example.addon;

import dev.axion.api.content.ChannelOutput;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleTypes;

/** The client side of {@link ExampleExhaust}: a client class, which only the channel's sink calls. */
final class ExampleExhaustSmoke {

    // --8<-- [start:smoke]
    /** The game tick of the last puff of each vehicle: a sink is called on every image, a puff is per tick at most. */
    private static final Map<UUID, Long> LAST = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, Long> eldest) {
            return size() > 256;
        }
    };

    private ExampleExhaustSmoke() {}

    /**
     * Puffs smoke at the node: every five ticks near idle, every tick at full speed, never at value 0 (engine off, the
     * track's gate closed).
     */
    static void puff(ChannelOutput output) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null || minecraft.isPaused() || !(output.value() > 0)) {
            return;
        }
        long tick = level.getGameTime();
        long every = Math.max(1, Math.round(5 - 4 * Math.min(1, output.value())));
        Long last = LAST.get(output.assembly());
        if (last != null && tick - last < every && tick >= last) {
            return;
        }
        LAST.put(output.assembly(), tick);
        level.addParticle(ParticleTypes.SMOKE, output.x(), output.y(), output.z(), 0, 0.02, 0);
    }
    // --8<-- [end:smoke]
}
