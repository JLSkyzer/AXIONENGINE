package com.example.addon;

import com.mojang.logging.LogUtils;
import dev.axion.api.AxionApi;
import dev.axion.api.content.ContentRegistrar;
import dev.axion.api.quality.QualityProfile;
import org.slf4j.Logger;

/**
 * What this mod does with AXION's quality: it logs every change with its cause, and makes its own effects lighter when
 * AXION itself is lightening what it draws or simulates. The addon guide quotes it.
 */
public final class ExampleQuality {

    private static final Logger LOGGER = LogUtils.getLogger();

    private ExampleQuality() {}

    // --8<-- [start:listen]
    /** Registered with the rest of this mod's content: called once per change, on the thread that applies it. */
    static void register(ContentRegistrar registrar) {
        registrar.registerQualityListener((profile, cause) -> LOGGER.info("AXION quality: {}", cause));
    }
    // --8<-- [end:listen]

    // --8<-- [start:ask]
    /**
     * How many particles a puff of this mod's smoke should have, now. On a client it follows the render steps AXION
     * has taken; everywhere, a simulation under strain halves it. On the client's main thread or the server thread.
     */
    public static int particlesPerPuff() {
        return particlesPerPuff(AxionApi.get().quality());
    }

    static int particlesPerPuff(QualityProfile quality) {
        int bias = quality.render().map(render -> render.lodBias()).orElse(0);
        int particles = 8 >> bias;
        return quality.simulation().level() > 0 ? Math.max(1, particles / 2) : particles;
    }
    // --8<-- [end:ask]
}
